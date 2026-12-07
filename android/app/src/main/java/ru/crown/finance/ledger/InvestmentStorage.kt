package ru.crown.finance.ledger

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.LocalDate
import java.util.Base64
import java.util.Locale

private const val MAX_POSITION_ROWS = 1000
private const val MAX_POSITION_VERSIONS = 10_000
private const val MAX_POSITION_PAYLOAD = 256 * 1024

internal data class InvestmentPosition(
    val accountId: String,
    val code: String,
    val name: String,
    val kind: SecurityKind,
    val events: List<PositionEvent> = emptyList(),
    val prices: List<PositionPrice> = emptyList(),
) {
    fun validate() {
        require(accountId.length in 1..64 && name.trim() == name && name.length in 1..100) { "Введите название бумаги и выберите счёт" }
        require(code.length in 1..32 && code == code.uppercase(Locale.ROOT) &&
            code.none { it.isWhitespace() || it.isISOControl() }) { "Код бумаги — до 32 символов без пробелов" }
        require(events.size <= MAX_POSITION_ROWS && prices.size <= MAX_POSITION_ROWS) { "Слишком много событий или цен в позиции" }
        projectPosition(kind, events, prices, LocalDate.of(9999, 12, 31))
    }
}

@Entity(tableName = "investment_versions", indices = [Index(value = ["positionId", "sequence"]), Index(value = ["accountId"])])
internal data class InvestmentVersion(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val positionId: String,
    val accountId: String,
    val payload: String,
    val archived: Boolean,
    val recordedAt: Long,
) {
    fun position() = decodeInvestment(payload)
}

@Dao
internal interface InvestmentDao {
    @Query("SELECT * FROM investment_versions ORDER BY sequence") suspend fun versions(): List<InvestmentVersion>
    @Query("SELECT v.* FROM investment_versions v JOIN ledger_accounts a ON a.id = v.accountId WHERE a.currency = :currency ORDER BY v.sequence")
    suspend fun versionsForCurrency(currency: String): List<InvestmentVersion>

    @Query("SELECT EXISTS(SELECT 1 FROM investment_versions WHERE accountId = :accountId)")
    suspend fun usesAccount(accountId: String): Boolean

    @Insert suspend fun insert(row: InvestmentVersion)
}

internal fun currentInvestmentVersions(versions: List<InvestmentVersion>) = versions.associateBy { it.positionId }.values

internal fun checkInvestmentEdit(position: InvestmentPosition, previous: InvestmentPosition?, accounts: List<Account>) {
    position.validate()
    require(previous == null || (position.accountId == previous.accountId && position.kind == previous.kind)) {
        "Счёт и вид сохранённой позиции изменить нельзя"
    }
    require(accounts.any { it.id == position.accountId && it.kind == AccountKind.Brokerage }) { "Выберите брокерский счёт" }
}

internal fun validateInvestmentVersions(versions: List<InvestmentVersion>, accounts: List<Account>) {
    require(versions.size <= MAX_POSITION_VERSIONS && versions.all { it.sequence > 0 && it.recordedAt >= 0 })
    require(versions.zipWithNext().all { (old, new) -> old.sequence < new.sequence })
    val current = mutableMapOf<String, Pair<InvestmentVersion, InvestmentPosition>>()
    val usedCodes = mutableMapOf<Pair<String, String>, String>()
    for (version in versions) {
        require(version.positionId.length in 1..64)
        val value = version.position()
        require(version.accountId == value.accountId)
        val previous = current[version.positionId]
        require(previous != null || !version.archived)
        require(previous == null || previous.first.archived != version.archived || previous.second != value)
        checkInvestmentEdit(value, previous?.second, accounts)
        if (previous != null && !previous.first.archived) usedCodes.remove(previous.second.accountId to previous.second.code)
        if (!version.archived) require(usedCodes.put(value.accountId to value.code, version.positionId) == null) {
            "Бумага с этим кодом уже есть на выбранном счёте"
        }
        current[version.positionId] = version to value
    }
}

internal fun encodeInvestment(position: InvestmentPosition): String {
    position.validate()
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
        out.writeInt(1)
        out.writeUTF(position.accountId)
        out.writeUTF(position.code)
        out.writeUTF(position.name)
        out.writeUTF(position.kind.name)
        out.writeInt(position.events.size)
        position.events.forEach { event ->
            out.writeUTF(event.id)
            out.writeLong(event.date.toEpochDay())
            out.writeLong(event.sequence)
            when (event) {
                is PositionEvent.Trade -> {
                    out.writeByte(1); out.writeUTF(event.kind.name); out.writeLong(event.quantity)
                    out.writeLong(event.amount); out.writeLong(event.fee); out.writeBoolean(event.accruedInterest != null)
                    event.accruedInterest?.let(out::writeLong)
                }
                is PositionEvent.Distribution -> {
                    out.writeByte(2); out.writeLong(event.received); out.writeBoolean(event.coupon)
                }
                is PositionEvent.Split -> { out.writeByte(3); out.writeLong(event.multiplier) }
                is PositionEvent.Amortization -> {
                    out.writeByte(4); out.writeLong(event.quantity); out.writeLong(event.nominalBefore); out.writeLong(event.nominalAfter)
                }
            }
        }
        out.writeInt(position.prices.size)
        for (price in position.prices) {
            out.writeLong(price.date.toEpochDay())
            when (price) {
                is PositionPrice.PerUnit -> { out.writeByte(1); out.writeLong(price.minor) }
                is PositionPrice.BondQuote -> {
                    out.writeByte(2); out.writeUTF(price.percent.toPlainString())
                    out.writeLong(price.nominal); out.writeLong(price.accrued)
                }
            }
        }
    }
    require(bytes.size() <= MAX_POSITION_PAYLOAD)
    return Base64.getEncoder().encodeToString(bytes.toByteArray())
}

private fun decodeInvestment(text: String): InvestmentPosition {
    require(text.length in 1..MAX_POSITION_PAYLOAD * 2)
    val bytes = Base64.getDecoder().decode(text)
    require(bytes.size <= MAX_POSITION_PAYLOAD && Base64.getEncoder().encodeToString(bytes) == text)
    return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        require(input.readInt() == 1)
        val accountId = input.readUTF()
        val code = input.readUTF()
        val name = input.readUTF()
        val kind = SecurityKind.valueOf(input.readUTF())
        val events = List(input.readInt().also { require(it in 0..MAX_POSITION_ROWS) }) {
            val id = input.readUTF()
            val date = LocalDate.ofEpochDay(input.readLong())
            val sequence = input.readLong()
            when (input.readUnsignedByte()) {
                1 -> PositionEvent.Trade(id, date, sequence, TradeKind.valueOf(input.readUTF()), input.readLong(),
                    input.readLong(), input.readLong(), if (input.readBoolean()) input.readLong() else null)
                2 -> PositionEvent.Distribution(id, date, sequence, input.readLong(), input.readBoolean())
                3 -> PositionEvent.Split(id, date, sequence, input.readLong())
                4 -> PositionEvent.Amortization(id, date, sequence, input.readLong(), input.readLong(), input.readLong())
                else -> throw IllegalArgumentException("Неизвестное инвестиционное событие")
            }
        }
        val prices = List(input.readInt().also { require(it in 0..MAX_POSITION_ROWS) }) {
            val date = LocalDate.ofEpochDay(input.readLong())
            when (input.readUnsignedByte()) {
                1 -> PositionPrice.PerUnit(date, input.readLong())
                2 -> PositionPrice.BondQuote(date, input.readUTF().also { require(it.length <= 28) }.toBigDecimal(),
                    input.readLong(), input.readLong())
                else -> throw IllegalArgumentException("Неизвестный формат цены")
            }
        }
        require(input.read() == -1)
        InvestmentPosition(accountId, code, name, kind, events, prices)
    }
}

internal fun DataOutputStream.investments(versions: List<InvestmentVersion>) {
    writeInt(versions.size)
    for (version in versions) {
        writeLong(version.sequence)
        writeUTF(version.positionId)
        writeUTF(version.accountId)
        val bytes = version.payload.toByteArray(Charsets.US_ASCII)
        writeInt(bytes.size)
        write(bytes)
        writeBoolean(version.archived)
        writeLong(version.recordedAt)
    }
}

internal fun DataInputStream.investments(): List<InvestmentVersion> =
    List(readInt().also { require(it in 0..MAX_POSITION_VERSIONS) }) {
        val sequence = readLong()
        val id = readUTF()
        val accountId = readUTF()
        val size = readInt().also { require(it in 1..MAX_POSITION_PAYLOAD * 2) }
        val payload = ByteArray(size).also(::readFully).toString(Charsets.US_ASCII)
        InvestmentVersion(sequence, id, accountId, payload, readBoolean(), readLong())
    }

internal val investmentsMigration = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE investment_versions (sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, positionId TEXT NOT NULL, accountId TEXT NOT NULL, payload TEXT NOT NULL, archived INTEGER NOT NULL, recordedAt INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX index_investment_versions_positionId_sequence ON investment_versions(positionId, sequence)")
        db.execSQL("CREATE INDEX index_investment_versions_accountId ON investment_versions(accountId)")
    }
}
