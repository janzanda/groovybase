// Repeatable script: executed again whenever its content changes, after all versioned scripts.

import cz.groovybase.testapp.GreetingService

def greetings = ctx.getBean(GreetingService)

jdbc.queryForList('SELECT NAME FROM APP_ROLE', String).each { role ->
    jdbc.update('UPDATE APP_ROLE SET DESCRIPTION = ? WHERE NAME = ?', greetings.greet(role), role)
}
