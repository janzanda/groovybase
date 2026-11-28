// Sample script: uses a bean of the application and writes data through `jdbc`.
//
// Scripts must be idempotent: a script whose execution failed is executed again on the next start,
// and it may already have done part of its work (always when it runs without a transaction).

import cz.groovybase.testapp.GreetingService

def greetings = ctx.getBean(GreetingService)

jdbc.execute('CREATE TABLE IF NOT EXISTS APP_ROLE (NAME VARCHAR(50) PRIMARY KEY, DESCRIPTION VARCHAR(200))')

['ADMIN', 'EDITOR', 'READER'].each { role ->
    def exists = jdbc.queryForObject('SELECT COUNT(*) FROM APP_ROLE WHERE NAME = ?', Integer, role) > 0
    if (!exists) {
        jdbc.update('INSERT INTO APP_ROLE (NAME, DESCRIPTION) VALUES (?, ?)', role, greetings.greet(role))
        log.info('Created role {}', role)
    }
}

log.info('{} finished, application name is {}', scriptName, env.getProperty('spring.application.name'))
