package cz.groovybase.testsupport;

import java.util.List;

import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** Collects what one class logs while a test runs. Close it to stop collecting. */
public final class CapturedLog implements AutoCloseable {

    private final Logger logger;

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    public CapturedLog(Class<?> type) {
        this(type.getName());
    }

    /** Collects what the logger of this name and the loggers below it log. */
    public CapturedLog(String loggerName) {
        this.logger = (Logger) LoggerFactory.getLogger(loggerName);
        this.appender.start();
        this.logger.addAppender(this.appender);
    }

    /** The warnings logged so far that mention the given text, as formatted messages. */
    public List<String> warningsAbout(String text) {
        return List.copyOf(this.appender.list).stream().filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).filter(message -> message.contains(text)).toList();
    }

    /** Everything logged so far that mentions the given text, whatever its level, as formatted messages. */
    public List<String> messagesAbout(String text) {
        return List.copyOf(this.appender.list).stream().map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains(text)).toList();
    }

    /**
     * The value the logging context (MDC) had under the given key for every message logged so far that
     * mentions the given text; {@code null} where the key was not set.
     */
    public List<String> contextOf(String key, String text) {
        return List.copyOf(this.appender.list).stream().filter(event -> event.getFormattedMessage().contains(text))
                .map(event -> event.getMDCPropertyMap().get(key)).toList();
    }

    @Override
    public void close() {
        this.logger.detachAppender(this.appender);
        this.appender.stop();
    }
}
