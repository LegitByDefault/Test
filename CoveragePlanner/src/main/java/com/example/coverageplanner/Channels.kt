package com.example.coverageplanner

// Standard US FRS and GMRS channels.
class Channel(val name: String, val rx: Double)

private val SIMPLEX = doubleArrayOf(
    462.5625, 462.5875, 462.6125, 462.6375, 462.6625, 462.6875, 462.7125,
    467.5625, 467.5875, 467.6125, 467.6375, 467.6625, 467.6875, 467.7125,
    462.5500, 462.5750, 462.6000, 462.6250, 462.6500, 462.6750, 462.7000, 462.7250
)

// GMRS first so a saved G channel keeps its place.
internal val CHANNEL_LIST: List<Channel> =
    SIMPLEX.mapIndexed { i, f -> Channel("G${i + 1}", f) } +
    SIMPLEX.mapIndexed { i, f -> Channel("F${i + 1}", f) } +
    SIMPLEX.drop(14).map { Channel("R" + Math.round(it * 1000 % 1000), it) }
