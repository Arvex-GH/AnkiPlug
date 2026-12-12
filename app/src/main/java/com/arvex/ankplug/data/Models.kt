package com.arvex.ankplug.data

data class Deck(
    val id: Long,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class CardItem(
    val id: Long,
    val deckId: Long,
    val front: String,
    val back: String,
    val due: Long = System.currentTimeMillis(),
    val interval: Int = 0,
    val ease: Int = 2500,
    val reps: Int = 0,
    val lapses: Int = 0,
    val suspended: Boolean = false
)
