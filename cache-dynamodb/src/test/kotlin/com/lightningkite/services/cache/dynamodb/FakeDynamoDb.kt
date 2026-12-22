package com.lightningkite.services.cache.dynamodb

import software.amazon.awssdk.services.dynamodb.DynamoDbAsyncClient
import software.amazon.awssdk.services.dynamodb.model.*
import java.math.BigDecimal
import java.util.concurrent.CompletableFuture

private typealias Item = Map<String, AttributeValue>

/**
 * One in-memory DynamoDB table, for the requests [DynamoDbCache] makes.
 *
 * It evaluates the real condition and update expressions, following
 * https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/Expressions.OperatorsAndFunctions.html, and
 * throws on anything it doesn't know.  Like DynamoDB for up to a few days, it keeps expired items.
 */
internal class FakeDynamoDb : DynamoDbAsyncClient {
    private val items = HashMap<String, Item>()
    private var created = false
    private var timeToLive = TimeToLiveStatus.DISABLED

    /** Called with each request before it runs; may throw to fail it. */
    var onRequest: (DynamoDbRequest) -> Unit = {}

    override fun serviceName(): String = "dynamodb"
    override fun close() {}

    private fun <T> respond(request: DynamoDbRequest, body: () -> T): CompletableFuture<T> = try {
        CompletableFuture.completedFuture(synchronized(this) {
            onRequest(request)
            if (!created && request !is CreateTableRequest)
                throw ResourceNotFoundException.builder().message("Requested resource not found").build()
            body()
        })
    } catch (e: DynamoDbException) {
        CompletableFuture.failedFuture(e)
    }

    override fun createTable(request: CreateTableRequest) = respond(request) {
        if (created) throw ResourceInUseException.builder().message("Table already exists").build()
        created = true
        CreateTableResponse.builder().build()
    }

    override fun describeTable(request: DescribeTableRequest) = respond(request) {
        DescribeTableResponse.builder().table { it.tableStatus(TableStatus.ACTIVE) }.build()
    }

    override fun describeTimeToLive(request: DescribeTimeToLiveRequest) = respond(request) {
        DescribeTimeToLiveResponse.builder().timeToLiveDescription { it.timeToLiveStatus(timeToLive) }.build()
    }

    override fun updateTimeToLive(request: UpdateTimeToLiveRequest) = respond(request) {
        if (timeToLive == TimeToLiveStatus.ENABLED) invalid("TimeToLive is already enabled")
        timeToLive = TimeToLiveStatus.ENABLED
        UpdateTimeToLiveResponse.builder().build()
    }

    override fun getItem(request: GetItemRequest) = respond(request) {
        require(request.consistentRead() == true) { "A cache needs consistent reads" }
        GetItemResponse.builder().apply { items[request.key().getValue("key").s()]?.let { item(it) } }.build()
    }

    override fun putItem(request: PutItemRequest) = respond(request) {
        val key = request.item().getValue("key").s()
        val expressions = Expressions(request.expressionAttributeNames(), request.expressionAttributeValues())
        expressions.check(request.conditionExpression(), items[key])
        expressions.requireAllUsed()
        items[key] = request.item()
        PutItemResponse.builder().build()
    }

    override fun deleteItem(request: DeleteItemRequest) = respond(request) {
        val key = request.key().getValue("key").s()
        val expressions = Expressions(request.expressionAttributeNames(), request.expressionAttributeValues())
        expressions.check(request.conditionExpression(), items[key])
        expressions.requireAllUsed()
        val old = items.remove(key)
        DeleteItemResponse.builder().apply {
            if (request.returnValues() == ReturnValue.ALL_OLD && old != null) attributes(old)
        }.build()
    }

    override fun updateItem(request: UpdateItemRequest) = respond(request) {
        val key = request.key().getValue("key").s()
        val expressions = Expressions(request.expressionAttributeNames(), request.expressionAttributeValues())
        expressions.check(request.conditionExpression(), items[key])
        val updated = request.key() + items[key].orEmpty() + expressions.set(request.updateExpression(), items[key].orEmpty())
        expressions.requireAllUsed()
        items[key] = updated
        UpdateItemResponse.builder().apply {
            if (request.returnValues() == ReturnValue.ALL_NEW) attributes(updated)
        }.build()
    }
}

private fun invalid(message: String): Nothing =
    throw DynamoDbException.builder().message("ValidationException: $message").build()

/** Evaluates expressions using one request's `#names` and `:values`. */
private class Expressions(private val names: Map<String, String>, private val values: Item) {
    private val used = HashSet<String>()
    private var tokens = ArrayDeque<String>()
    private var item: Item = emptyMap()

    fun check(condition: String?, item: Item?) {
        if (condition == null) return
        start(condition, item.orEmpty())
        val result = or()
        if (tokens.isNotEmpty()) invalid("Syntax error near ${tokens.first()}")
        if (!result) throw ConditionalCheckFailedException.builder().message("The conditional request failed").build()
    }

    /** Runs a `SET` expression and returns the attributes it assigns. */
    fun set(update: String, item: Item): Item {
        start(update, item)
        expect("SET")
        return buildMap {
            do {
                val name = name(tokens.removeFirst())
                expect("=")
                val first = operand() ?: invalid("The provided expression refers to an attribute that does not exist in the item")
                put(name, if (accept("+")) AttributeValue.fromN((number(first) + number(operand()!!)).toPlainString()) else first)
            } while (accept(","))
            if (tokens.isNotEmpty()) invalid("Syntax error near ${tokens.first()}")
        }
    }

    fun requireAllUsed() {
        val unused = names.keys + values.keys - used
        if (unused.isNotEmpty()) invalid("Value provided in ExpressionAttributeNames or Values unused in expressions: $unused")
    }

    private fun start(expression: String, item: Item) {
        tokens = Regex("""[#:]?\w+|<=|>=|<>|\S""").findAll(expression).mapTo(ArrayDeque()) { it.value }
        this.item = item
    }

    private fun accept(token: String): Boolean = (tokens.firstOrNull() == token).also { if (it) tokens.removeFirst() }
    private fun expect(token: String) {
        if (!accept(token)) invalid("Syntax error: expected $token near ${tokens.firstOrNull()}")
    }

    private fun name(token: String): String {
        if (!token.startsWith("#")) invalid("$token may be a reserved word: use a # name")
        used.add(token)
        return names[token] ?: invalid("An expression attribute name used in the document path is not defined: $token")
    }

    private fun value(token: String): AttributeValue {
        used.add(token)
        return values[token] ?: invalid("An expression attribute value used in expression is not defined: $token")
    }

    private fun number(value: AttributeValue): BigDecimal =
        value.n()?.toBigDecimal() ?: invalid("An operand in the update expression has an incorrect data type")

    private fun or(): Boolean {
        var result = and()
        while (accept("OR")) result = and() || result
        return result
    }

    private fun and(): Boolean {
        var result = term()
        while (accept("AND")) result = term() && result
        return result
    }

    private fun term(): Boolean {
        if (accept("(")) return or().also { expect(")") }
        if (accept("attribute_exists")) return inParentheses { attribute() != null }
        if (accept("attribute_not_exists")) return inParentheses { attribute() == null }
        if (accept("attribute_type")) return inParentheses {
            val attribute = attribute()
            expect(",")
            val type = value(tokens.removeFirst()).s()
            attribute?.type()?.name == if (type == "NULL") "NUL" else type
        }
        val left = operand()
        val comparator = tokens.removeFirst()
        val right = operand()
        if (left == null || right == null) return false
        if (comparator == "=") return equal(left, right)
        if (left.type() != right.type()) return false
        val order = when (left.type()) {
            AttributeValue.Type.N -> number(left).compareTo(number(right))
            AttributeValue.Type.S -> left.s().compareTo(right.s())
            else -> invalid("Invalid operand type for $comparator: ${left.type()}")
        }
        return when (comparator) {
            "<" -> order < 0
            "<=" -> order <= 0
            ">" -> order > 0
            ">=" -> order >= 0
            else -> invalid("Unknown comparator $comparator")
        }
    }

    private fun <T> inParentheses(body: () -> T): T {
        expect("(")
        return body().also { expect(")") }
    }

    private fun attribute(): AttributeValue? = item[name(tokens.removeFirst())]

    private fun operand(): AttributeValue? {
        if (accept("if_not_exists")) return inParentheses {
            val current = attribute()
            expect(",")
            val default = operand()
            current ?: default
        }
        return if (tokens.first().startsWith(":")) value(tokens.removeFirst()) else attribute()
    }

    /** Numbers are equal by value (1 and 1.0), at any depth. */
    private fun equal(left: AttributeValue, right: AttributeValue): Boolean = when {
        left.type() != right.type() -> false
        left.type() == AttributeValue.Type.N -> number(left).compareTo(number(right)) == 0
        left.type() == AttributeValue.Type.L ->
            left.l().size == right.l().size && left.l().zip(right.l()).all { (a, b) -> equal(a, b) }
        left.type() == AttributeValue.Type.M ->
            left.m().keys == right.m().keys && left.m().all { (key, value) -> equal(value, right.m().getValue(key)) }
        else -> left == right
    }
}
