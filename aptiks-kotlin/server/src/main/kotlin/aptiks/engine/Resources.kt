package aptiks.engine

object Res {
    fun lines(name: String): List<String> =
        Res::class.java.getResourceAsStream("/$name")!!.bufferedReader().readLines().filter { it.isNotBlank() }
}

data class Named(val names: List<String>) { val name get() = names.first() }
data class Category(val id: String, val label: String, val items: List<Named>)
data class Country(val code: String, val names: List<String>) { val name get() = names.first() }

object GameData {
    val words: Set<String> by lazy { Res.lines("dictionary.txt").map { it.trim() }.toHashSet() }
    val wordsByLetter: Map<Char, List<String>> by lazy { words.groupBy { it[0] } }
    val startLetters: List<Char> by lazy { wordsByLetter.filter { it.value.size >= 3 }.keys.sorted() }
    val paragraphs by lazy { Res.lines("paragraphs.txt") }
    val sentences by lazy { Res.lines("sentences.txt") }
    val wikiPairs by lazy { Res.lines("wikipairs.txt").map { val (a, b) = it.split('|'); a to b } }
    val categories: List<Category> by lazy {
        val out = mutableListOf<Pair<List<String>, MutableList<Named>>>()
        for (line in Res.lines("categories.txt")) {
            if (line.startsWith("#")) out += line.drop(1).split('|') to mutableListOf()
            else out.last().second += Named(line.split('|'))
        }
        out.map { (head, items) -> Category(head[0], head[1], items) }
    }
    private val shapeCodes by lazy { Res.lines("shapes.txt").map { it.substringBefore(';') }.toSet() }
    val countries: List<Country> by lazy {
        Res.lines("countries.txt").map { it.split('|') }.map { Country(it[0], it.drop(1)) }.filter { it.code in shapeCodes }
    }
}
