package com.skywatch360.gcs.missions

import java.util.Locale

/**
 * "QGC WPL 110" waypoint files, as saved by Mission Planner ("Save WP File", *.waypoints) and
 * QGroundControl (legacy text export). One item per line, tab or space separated:
 *
 *   seq  current  frame  command  p1  p2  p3  p4  lat  lon  alt  autocontinue
 *
 * Item 0 is the home position, as ArduPilot expects.
 */
object WaypointFile {
    class FormatException(message: String) : Exception(message)

    private const val HEADER = "QGC WPL 110"

    fun parse(text: String): List<MissionItem> {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) throw FormatException("File is empty")
        if (!lines[0].startsWith("QGC WPL")) throw FormatException("Not a waypoint file (first line must be \"$HEADER\")")
        if (lines[0].split(Regex("\\s+")).getOrNull(2) != "110") throw FormatException("Unsupported version: ${lines[0]} (expected $HEADER)")
        val items = lines.drop(1).mapIndexed { i, line ->
            val f = line.split(Regex("\\s+"))
            if (f.size < 12) throw FormatException("Line ${i + 2}: expected 12 fields, found ${f.size}")
            fun num(idx: Int, name: String) = f[idx].toDoubleOrNull() ?: throw FormatException("Line ${i + 2}: bad $name \"${f[idx]}\"")
            fun int(idx: Int, name: String) = f[idx].toIntOrNull() ?: throw FormatException("Line ${i + 2}: bad $name \"${f[idx]}\"")
            MissionItem(
                seq = int(0, "seq"),
                command = int(3, "command"),
                frame = int(2, "frame"),
                lat = num(8, "latitude"),
                lon = num(9, "longitude"),
                alt = num(10, "altitude"),
                param1 = num(4, "param1").toFloat(),
                param2 = num(5, "param2").toFloat(),
                param3 = num(6, "param3").toFloat(),
                param4 = num(7, "param4").toFloat(),
                autocontinue = int(11, "autocontinue") != 0,
            )
        }
        if (items.isEmpty()) throw FormatException("File contains no mission items")
        return items
    }

    fun write(items: List<MissionItem>): String = buildString {
        append(HEADER).append('\n')
        for (it in items) {
            append(
                String.format(
                    Locale.US, "%d\t%d\t%d\t%d\t%.8f\t%.8f\t%.8f\t%.8f\t%.8f\t%.8f\t%.6f\t%d\n",
                    it.seq, if (it.seq == 0) 1 else 0, it.frame, it.command, it.param1, it.param2, it.param3, it.param4,
                    it.lat, it.lon, it.alt, if (it.autocontinue) 1 else 0,
                ),
            )
        }
    }
}
