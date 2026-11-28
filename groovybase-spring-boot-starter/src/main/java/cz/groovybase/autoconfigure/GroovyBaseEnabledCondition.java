package cz.groovybase.autoconfigure;

import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches unless groovybase is switched off with {@code groovybase.enabled=false} or
 * {@code groovybase.mode=off}.
 */
class GroovyBaseEnabledCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        ConditionMessage.Builder message = ConditionMessage.forCondition("groovybase");
        if (!isEnabled(context.getEnvironment())) {
            return ConditionOutcome.noMatch(message.because("groovybase.enabled is false"));
        }
        if (mode(context.getEnvironment()) == GroovyBaseMode.OFF) {
            return ConditionOutcome.noMatch(message.because("groovybase.mode is off"));
        }
        return ConditionOutcome.match(message.because("enabled"));
    }

    static boolean isEnabled(Environment environment) {
        return Binder.get(environment).bind("groovybase.enabled", Boolean.class).orElse(true);
    }

    static GroovyBaseMode mode(Environment environment) {
        return Binder.get(environment).bind("groovybase.mode", GroovyBaseMode.class).orElse(GroovyBaseMode.AUTO);
    }
}
