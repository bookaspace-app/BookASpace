package app.bookaspace.importer

import com.mysql.cj.MysqlConnection
import com.mysql.cj.Query
import com.mysql.cj.interceptors.QueryInterceptor
import com.mysql.cj.log.Log
import com.mysql.cj.protocol.Resultset
import com.mysql.cj.protocol.ServerSession
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/** Counts what the driver really sends about the `accounts` table, after it has put a batch into one statement. Named in a JDBC URL as `queryInterceptors`. */
class CountingInterceptor : QueryInterceptor {
    override fun init(conn: MysqlConnection, props: Properties, log: Log): QueryInterceptor = this

    override fun <T : Resultset> preProcess(sql: Supplier<String>?, interceptedQuery: Query?): T? = null

    override fun executeTopLevelOnly() = false

    override fun destroy() = Unit

    override fun <T : Resultset> postProcess(sql: Supplier<String>?, interceptedQuery: Query?, originalResultSet: T?, serverSession: ServerSession?): T? {
        if (sql?.get()?.let(ABOUT_ACCOUNTS::containsMatchIn) == true) accountStatements.incrementAndGet()
        return null
    }

    companion object {
        val accountStatements = AtomicInteger()
        private val ABOUT_ACCOUNTS = Regex("^(SELECT .* FROM|INSERT INTO|UPDATE) `?accounts\\b", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }
}
