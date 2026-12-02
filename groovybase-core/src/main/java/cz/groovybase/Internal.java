package cz.groovybase;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks what is public in the Java sense and still not part of the public API of groovybase. It is
 * public because groovybase uses it across its own packages and modules; it can change or disappear in
 * any release, and the build does not check it for compatibility.
 *
 * <p>Everything public that does not carry this annotation is public API.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.TYPE, ElementType.CONSTRUCTOR, ElementType.METHOD, ElementType.FIELD })
public @interface Internal {
}
