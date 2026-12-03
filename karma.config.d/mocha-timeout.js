// Mocha's default of 2 s fails the tests that are slow, not wrong; the Node test tasks carry 120 s in build.gradle.kts (useMocha).
config.client = config.client || {}
config.client.mocha = Object.assign({}, config.client.mocha, { timeout: 120000 })
