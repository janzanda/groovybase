package cz.groovybase.script;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.util.ResourceUtils;
import org.springframework.util.StringUtils;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Loads the scripts listed in a master file, in the order in which the file lists them.
 *
 * <p>A master file is an XML document:
 * <pre>{@code
 * <groovybase>
 *     <include file="1.0/init-roles.groovy"/>
 *     <include file="1.0/refresh-permissions.groovy" runOnChange="true"/>
 *     <include file="1.1/master.xml"/>
 *     <include file="classpath:/shared/audit.groovy"/>
 * </groovybase>
 * }</pre>
 * A {@code file} without a prefix is relative to the master file that contains it; one with a prefix
 * such as {@code classpath:} or {@code file:} is taken as it is. A file whose name ends with
 * {@code .xml} is another master file, whose scripts take the place of the include; every other file
 * is a script.
 *
 * <p>The name of a script file is free. A script is identified by its path, it is executed once, and
 * {@code runOnChange="true"} makes it repeatable. That path is the one the master files spell out,
 * relative to the directory of the outermost master file (for a file with a prefix, the location
 * with its prefix), so it does not depend on where the application is installed.
 *
 * <p>A script that had to be repaired after it was executed names the checksums of its earlier contents
 * in {@code validChecksum}, each written in full and separated by commas or white space. Where the
 * changelog says that the script was executed with one of them, it is up to date; see
 * {@link MigrationScript#validChecksums()}.
 *
 * <p>The file is read strictly: an unknown element or attribute, a file that does not exist and a
 * file that is included twice are errors, so that a typo cannot silently drop or repeat a script.
 */
public class MasterFileScriptLocator implements ScriptLocator {

    private static final String ROOT = "groovybase";

    private static final String INCLUDE = "include";

    private static final String FILE = "file";

    private static final String RUN_ON_CHANGE = "runOnChange";

    private static final String VALID_CHECKSUM = "validChecksum";

    private static final String MASTER_SUFFIX = ".xml";

    private static final ErrorHandler FAIL_ON_ERROR = new ErrorHandler() {

        @Override
        public void warning(SAXParseException exception) {
        }

        @Override
        public void error(SAXParseException exception) throws SAXException {
            throw exception;
        }

        @Override
        public void fatalError(SAXParseException exception) throws SAXException {
            throw exception;
        }
    };

    private final ResourceLoader loader;

    private final String location;

    /**
     * @param loader   resolves the master file and the includes that have a prefix
     * @param location resource location of the master file, with a prefix:
     *                 {@code classpath:/groovybase/master.xml}, {@code file:/etc/app/master.xml}
     */
    public MasterFileScriptLocator(ResourceLoader loader, String location) {
        this.loader = loader;
        this.location = location;
    }

    @Override
    public List<MigrationScript> locate() {
        if (!ResourceUtils.isUrl(this.location)) {
            throw new ScriptValidationException("Master file '" + this.location + "' is not a resource location:"
                    + " it needs a prefix, as in classpath:/groovybase/master.xml or file:/etc/app/master.xml");
        }
        Resource master = this.loader.getResource(this.location);
        if (!master.exists()) {
            throw new ScriptValidationException("Master file " + this.location + " does not exist");
        }
        List<MigrationScript> scripts = new ArrayList<>();
        load(master, describe(master), "", new ArrayDeque<>(), new HashMap<>(), scripts);
        return scripts;
    }

    /**
     * @param directory  the directory of the master file as the master files spell it out: empty for
     *                   the outermost one, otherwise ending with a slash
     * @param chain      the master files being read, outermost first
     * @param includedBy every file included so far and the master file that included it
     */
    private void load(Resource master, String masterLocation, String directory, Deque<String> chain,
            Map<String, String> includedBy, List<MigrationScript> scripts) {
        chain.addLast(masterLocation);
        for (Include include : includes(master, masterLocation)) {
            String path = include.file();
            Resource target = resolve(master, masterLocation, path);
            if (!target.exists()) {
                throw new ScriptValidationException("Master file " + masterLocation + " includes '" + path
                        + "', but " + target.getDescription() + " does not exist");
            }
            String targetLocation = describe(target);
            if (chain.contains(targetLocation)) {
                throw new ScriptValidationException("Master file " + masterLocation + " includes '" + path
                        + "', which includes it in turn: " + String.join(" -> ", chain) + " -> " + targetLocation);
            }
            String firstIncludedBy = includedBy.putIfAbsent(targetLocation, masterLocation);
            if (firstIncludedBy != null) {
                throw new ScriptValidationException(targetLocation + " is included twice: by " + firstIncludedBy
                        + (firstIncludedBy.equals(masterLocation) ? " in two places" : " and by " + masterLocation));
            }
            String spelledOut = StringUtils.cleanPath(ResourceUtils.isUrl(path) ? path : directory + path);
            if (isMasterFile(target)) {
                if (include.runOnChange() != null) {
                    throw new ScriptValidationException("Master file " + masterLocation + ": " + RUN_ON_CHANGE
                            + " belongs to a script, but '" + path + "' is a master file");
                }
                if (include.validChecksums() != null) {
                    throw new ScriptValidationException("Master file " + masterLocation + ": " + VALID_CHECKSUM
                            + " belongs to a script, but '" + path + "' is a master file");
                }
                load(target, targetLocation, spelledOut.substring(0, spelledOut.lastIndexOf('/') + 1), chain,
                        includedBy, scripts);
            }
            else {
                MigrationScript script = read(target, targetLocation, spelledOut,
                        Boolean.TRUE.equals(include.runOnChange()));
                scripts.add(include.validChecksums() != null ? script.withValidChecksums(include.validChecksums())
                        : script);
            }
        }
        chain.removeLast();
    }

    private static MigrationScript read(Resource resource, String location, String path, boolean repeatable) {
        try (InputStream in = resource.getInputStream()) {
            return MigrationScript.of(path, location, in.readAllBytes(), repeatable);
        }
        catch (IOException ex) {
            throw new ScriptValidationException("Cannot read script " + location, ex);
        }
    }

    private static String describe(Resource resource) {
        try {
            return resource.getURL().toString();
        }
        catch (IOException ex) {
            return resource.getDescription();
        }
    }

    private static boolean isMasterFile(Resource resource) {
        String fileName = resource.getFilename();
        return fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(MASTER_SUFFIX);
    }

    private Resource resolve(Resource master, String masterLocation, String path) {
        if (ResourceUtils.isUrl(path)) {
            return this.loader.getResource(path);
        }
        if (path.startsWith("/")) {
            throw new ScriptValidationException("Master file " + masterLocation + " includes '" + path
                    + "': a path is relative to the master file and must not start with a slash. To point"
                    + " somewhere else, give it a prefix, as in classpath:" + path + " or file:" + path);
        }
        try {
            return master.createRelative(path);
        }
        catch (IOException ex) {
            throw new ScriptValidationException("Master file " + masterLocation + " includes '" + path
                    + "', which cannot be resolved", ex);
        }
    }

    /** The includes of one master file, in document order. */
    private static List<Include> includes(Resource master, String masterLocation) {
        Element root = parse(master, masterLocation).getDocumentElement();
        if (!ROOT.equals(root.getTagName())) {
            throw new ScriptValidationException("Master file " + masterLocation + ": the root element must be <"
                    + ROOT + ">, not <" + root.getTagName() + ">");
        }
        requireAttributes(root, masterLocation);
        List<Include> files = new ArrayList<>();
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element element) {
                if (!INCLUDE.equals(element.getTagName())) {
                    throw new ScriptValidationException("Master file " + masterLocation + ": unknown element <"
                            + element.getTagName() + ">, expected <" + INCLUDE + " " + FILE + "=\"...\"/>");
                }
                requireAttributes(element, masterLocation, FILE, RUN_ON_CHANGE, VALID_CHECKSUM);
                requireNoContent(element, masterLocation);
                String file = element.getAttribute(FILE).strip();
                if (file.isEmpty()) {
                    throw new ScriptValidationException("Master file " + masterLocation + ": <" + INCLUDE
                            + "> needs a " + FILE + " attribute with the path of a script or of a master file");
                }
                files.add(new Include(file, runOnChange(element, file, masterLocation),
                        validChecksums(element, file, masterLocation)));
            }
            else {
                requireNoText(child, root, masterLocation);
            }
        }
        return files;
    }

    /** {@code null} if the include does not say. */
    private static Boolean runOnChange(Element include, String file, String masterLocation) {
        if (!include.hasAttribute(RUN_ON_CHANGE)) {
            return null;
        }
        String value = include.getAttribute(RUN_ON_CHANGE).strip();
        if (!value.equals("true") && !value.equals("false")) {
            throw new ScriptValidationException("Master file " + masterLocation + ": " + RUN_ON_CHANGE + " of '"
                    + file + "' must be true or false, not '" + value + "'");
        }
        return Boolean.valueOf(value);
    }

    /** The checksums the include lists, {@code null} if it does not have the attribute. */
    private static List<String> validChecksums(Element include, String file, String masterLocation) {
        if (!include.hasAttribute(VALID_CHECKSUM)) {
            return null;
        }
        List<String> checksums = Arrays.stream(include.getAttribute(VALID_CHECKSUM).split("[\\s,]+"))
                .filter(checksum -> !checksum.isEmpty()).toList();
        if (checksums.isEmpty()) {
            throw new ScriptValidationException("Master file " + masterLocation + ": " + VALID_CHECKSUM + " of '"
                    + file + "' is empty; it takes the checksums the script was executed with");
        }
        return checksums;
    }

    private static Document parse(Resource master, String masterLocation) {
        try (InputStream in = master.getInputStream()) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // A master file is a plain list; a document type would only be a way to pull in other files.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(FAIL_ON_ERROR);
            return builder.parse(in);
        }
        catch (IOException ex) {
            throw new ScriptValidationException("Cannot read master file " + masterLocation, ex);
        }
        catch (SAXException | ParserConfigurationException ex) {
            throw new ScriptValidationException("Master file " + masterLocation + " is not a valid XML document: "
                    + ex.getMessage(), ex);
        }
    }

    private static void requireAttributes(Element element, String masterLocation, String... allowed) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            String name = attributes.item(i).getNodeName();
            if (!List.of(allowed).contains(name)) {
                throw new ScriptValidationException("Master file " + masterLocation + ": unknown attribute '" + name
                        + "' of <" + element.getTagName() + ">");
            }
        }
    }

    private static void requireNoContent(Element element, String masterLocation) {
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element nested) {
                throw new ScriptValidationException("Master file " + masterLocation + ": unknown element <"
                        + nested.getTagName() + "> inside <" + element.getTagName() + ">");
            }
            requireNoText(child, element, masterLocation);
        }
    }

    /** Comments and white space may stand anywhere; any other text is most likely a path outside an include. */
    private static void requireNoText(Node node, Element parent, String masterLocation) {
        if ((node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE)
                && !node.getTextContent().isBlank()) {
            throw new ScriptValidationException("Master file " + masterLocation + ": unexpected text '"
                    + node.getTextContent().strip() + "' in <" + parent.getTagName() + ">; a path belongs to <"
                    + INCLUDE + " " + FILE + "=\"...\"/>");
        }
    }

    /**
     * @param file           path as written in the master file
     * @param runOnChange    the attribute of the same name, {@code null} if absent
     * @param validChecksums the checksums of the attribute {@code validChecksum}, {@code null} if absent
     */
    private record Include(String file, Boolean runOnChange, List<String> validChecksums) {
    }
}
