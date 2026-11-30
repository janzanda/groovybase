// Repeatable script (runOnChange="true" in master.xml): executed again whenever its content changes.

import cz.groovybase.testapp.GreetingService

def greetings = ctx.getBean(GreetingService)

jdbc.queryForList('SELECT NAME FROM APP_ROLE', String).each { role ->
    jdbc.update('UPDATE APP_ROLE SET DESCRIPTION = ? WHERE NAME = ?', greetings.greet(role), role)
}
