package pw.binom.db.klmdb.korm

internal expect fun ormTestTempDir(prefix: String): String

internal expect fun ormTestDeleteDir(path: String)
