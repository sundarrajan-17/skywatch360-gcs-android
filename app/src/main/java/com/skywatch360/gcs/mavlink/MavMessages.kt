package com.skywatch360.gcs.mavlink

/**
 * MAVLink message definitions used by the GCS (common.xml + EKF_STATUS_REPORT from
 * ardupilotmega.xml). Fields are written in wire order. Base lengths and CRC_EXTRA values are
 * cross-checked in the simulator (simulator/skywatch_sim/mavlink2.py), which recomputes
 * CRC_EXTRA from the field lists, and by golden-frame unit tests.
 */
data class MessageSpec(val id: Int, val name: String, val length: Int, val crcExtra: Int)

sealed interface MavMessage {
    val msgId: Int
    fun toPayload(): ByteArray
}

object MavMessages {
    private val specs: Map<Int, MessageSpec> = listOf(
        MessageSpec(Heartbeat.ID, "HEARTBEAT", 9, 50),
        MessageSpec(SysStatus.ID, "SYS_STATUS", 31, 124),
        MessageSpec(GpsRawInt.ID, "GPS_RAW_INT", 30, 24),
        MessageSpec(Attitude.ID, "ATTITUDE", 28, 39),
        MessageSpec(GlobalPositionInt.ID, "GLOBAL_POSITION_INT", 28, 104),
        MessageSpec(MissionRequest.ID, "MISSION_REQUEST", 4, 230),
        MessageSpec(MissionCurrent.ID, "MISSION_CURRENT", 2, 28),
        MessageSpec(MissionRequestList.ID, "MISSION_REQUEST_LIST", 2, 132),
        MessageSpec(MissionCount.ID, "MISSION_COUNT", 4, 221),
        MessageSpec(MissionClearAll.ID, "MISSION_CLEAR_ALL", 2, 232),
        MessageSpec(MissionItemReached.ID, "MISSION_ITEM_REACHED", 2, 11),
        MessageSpec(MissionAck.ID, "MISSION_ACK", 3, 153),
        MessageSpec(MissionRequestInt.ID, "MISSION_REQUEST_INT", 4, 196),
        MessageSpec(MissionItemInt.ID, "MISSION_ITEM_INT", 37, 38),
        MessageSpec(VfrHud.ID, "VFR_HUD", 20, 20),
        MessageSpec(CommandLong.ID, "COMMAND_LONG", 33, 152),
        MessageSpec(CommandAck.ID, "COMMAND_ACK", 3, 143),
        MessageSpec(SetPositionTargetGlobalInt.ID, "SET_POSITION_TARGET_GLOBAL_INT", 53, 5),
        MessageSpec(BatteryStatus.ID, "BATTERY_STATUS", 36, 154),
        MessageSpec(EkfStatusReport.ID, "EKF_STATUS_REPORT", 22, 71),
        MessageSpec(HomePosition.ID, "HOME_POSITION", 52, 104),
        MessageSpec(StatusText.ID, "STATUSTEXT", 51, 83),
        MessageSpec(CameraFovStatus.ID, "CAMERA_FOV_STATUS", 52, 22),
        MessageSpec(ExtendedSysState.ID, "EXTENDED_SYS_STATE", 2, 130),
    ).associateBy { it.id }

    fun spec(id: Int): MessageSpec? = specs[id]

    fun decode(frame: MavFrame): MavMessage? {
        val spec = specs[frame.msgId] ?: return null
        val r = PayloadReader(frame.payload, spec.length)
        return when (frame.msgId) {
            Heartbeat.ID -> Heartbeat.read(r)
            SysStatus.ID -> SysStatus.read(r)
            GpsRawInt.ID -> GpsRawInt.read(r)
            Attitude.ID -> Attitude.read(r)
            GlobalPositionInt.ID -> GlobalPositionInt.read(r)
            MissionRequest.ID -> MissionRequest.read(r)
            MissionCurrent.ID -> MissionCurrent(r.u16())
            MissionRequestList.ID -> MissionRequestList(r.u8(), r.u8())
            MissionCount.ID -> MissionCount(r.u16(), r.u8(), r.u8())
            MissionClearAll.ID -> MissionClearAll(r.u8(), r.u8())
            MissionItemReached.ID -> MissionItemReached(r.u16())
            MissionAck.ID -> MissionAck(r.u8(), r.u8(), r.u8())
            MissionRequestInt.ID -> MissionRequestInt.read(r)
            MissionItemInt.ID -> MissionItemInt.read(r)
            VfrHud.ID -> VfrHud.read(r)
            CommandLong.ID -> CommandLong.read(r)
            CommandAck.ID -> CommandAck(r.u16(), r.u8())
            SetPositionTargetGlobalInt.ID -> SetPositionTargetGlobalInt.read(r)
            BatteryStatus.ID -> BatteryStatus.read(r)
            EkfStatusReport.ID -> EkfStatusReport.read(r)
            HomePosition.ID -> HomePosition.read(r)
            StatusText.ID -> StatusText(r.u8(), r.chars(50))
            CameraFovStatus.ID -> CameraFovStatus.read(r)
            ExtendedSysState.ID -> ExtendedSysState(r.u8(), r.u8())
            else -> null
        }
    }
}

/** Landed state reported by the autopilot (MAV_LANDED_STATE). */
data class ExtendedSysState(val vtolState: Int, val landedState: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(2).u8(vtolState).u8(landedState).bytes()

    companion object {
        const val ID = 245
        const val LANDED_UNDEFINED = 0
        const val LANDED_ON_GROUND = 1
    }
}

data class Heartbeat(
    val customMode: Long,
    val type: Int,
    val autopilot: Int,
    val baseMode: Int,
    val systemStatus: Int,
    val mavlinkVersion: Int = 3,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(9).u32(customMode).u8(type).u8(autopilot).u8(baseMode)
        .u8(systemStatus).u8(mavlinkVersion).bytes()

    companion object {
        const val ID = 0
        fun read(r: PayloadReader) = Heartbeat(r.u32(), r.u8(), r.u8(), r.u8(), r.u8(), r.u8())
    }
}

data class SysStatus(
    val sensorsPresent: Long,
    val sensorsEnabled: Long,
    val sensorsHealth: Long,
    val load: Int,
    val voltageBatteryMv: Int,
    val currentBatteryCa: Int,
    val dropRateComm: Int,
    val errorsComm: Int,
    val batteryRemaining: Int,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(31).u32(sensorsPresent).u32(sensorsEnabled).u32(sensorsHealth)
        .u16(load).u16(voltageBatteryMv).u16(currentBatteryCa).u16(dropRateComm).u16(errorsComm)
        .u16(0).u16(0).u16(0).u16(0).u8(batteryRemaining).bytes()

    companion object {
        const val ID = 1
        fun read(r: PayloadReader): SysStatus {
            val present = r.u32(); val enabled = r.u32(); val health = r.u32()
            val load = r.u16(); val v = r.u16(); val c = r.i16(); val drop = r.u16(); val err = r.u16()
            repeat(4) { r.u16() }
            return SysStatus(present, enabled, health, load, v, c, drop, err, r.i8())
        }
    }
}

data class GpsRawInt(
    val timeUsec: Long,
    val lat: Int,
    val lon: Int,
    val alt: Int,
    val eph: Int,
    val epv: Int,
    val vel: Int,
    val cog: Int,
    val fixType: Int,
    val satellitesVisible: Int,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(30).u64(timeUsec).i32(lat).i32(lon).i32(alt).u16(eph).u16(epv)
        .u16(vel).u16(cog).u8(fixType).u8(satellitesVisible).bytes()

    companion object {
        const val ID = 24
        fun read(r: PayloadReader) =
            GpsRawInt(r.u64(), r.i32(), r.i32(), r.i32(), r.u16(), r.u16(), r.u16(), r.u16(), r.u8(), r.u8())
    }
}

data class Attitude(
    val timeBootMs: Long,
    val roll: Float,
    val pitch: Float,
    val yaw: Float,
    val rollSpeed: Float,
    val pitchSpeed: Float,
    val yawSpeed: Float,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(28).u32(timeBootMs).f32(roll).f32(pitch).f32(yaw).f32(rollSpeed)
        .f32(pitchSpeed).f32(yawSpeed).bytes()

    companion object {
        const val ID = 30
        fun read(r: PayloadReader) = Attitude(r.u32(), r.f32(), r.f32(), r.f32(), r.f32(), r.f32(), r.f32())
    }
}

data class GlobalPositionInt(
    val timeBootMs: Long,
    val lat: Int,
    val lon: Int,
    val altMm: Int,
    val relativeAltMm: Int,
    val vx: Int,
    val vy: Int,
    val vz: Int,
    val hdgCdeg: Int,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(28).u32(timeBootMs).i32(lat).i32(lon).i32(altMm).i32(relativeAltMm)
        .u16(vx).u16(vy).u16(vz).u16(hdgCdeg).bytes()

    companion object {
        const val ID = 33
        fun read(r: PayloadReader) =
            GlobalPositionInt(r.u32(), r.i32(), r.i32(), r.i32(), r.i32(), r.i16(), r.i16(), r.i16(), r.u16())
    }
}

data class MissionRequest(val seq: Int, val targetSystem: Int, val targetComponent: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(4).u16(seq).u8(targetSystem).u8(targetComponent).bytes()

    companion object {
        const val ID = 40
        fun read(r: PayloadReader) = MissionRequest(r.u16(), r.u8(), r.u8())
    }
}

data class MissionCurrent(val seq: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(2).u16(seq).bytes()

    companion object {
        const val ID = 42
    }
}

data class MissionRequestList(val targetSystem: Int, val targetComponent: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(2).u8(targetSystem).u8(targetComponent).bytes()

    companion object {
        const val ID = 43
    }
}

data class MissionCount(val count: Int, val targetSystem: Int, val targetComponent: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(4).u16(count).u8(targetSystem).u8(targetComponent).bytes()

    companion object {
        const val ID = 44
    }
}

data class MissionClearAll(val targetSystem: Int, val targetComponent: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(2).u8(targetSystem).u8(targetComponent).bytes()

    companion object {
        const val ID = 45
    }
}

data class MissionItemReached(val seq: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(2).u16(seq).bytes()

    companion object {
        const val ID = 46
    }
}

data class MissionAck(val targetSystem: Int, val targetComponent: Int, val type: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(3).u8(targetSystem).u8(targetComponent).u8(type).bytes()

    companion object {
        const val ID = 47
        const val MAV_MISSION_ACCEPTED = 0
    }
}

data class MissionRequestInt(val seq: Int, val targetSystem: Int, val targetComponent: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(4).u16(seq).u8(targetSystem).u8(targetComponent).bytes()

    companion object {
        const val ID = 51
        fun read(r: PayloadReader) = MissionRequestInt(r.u16(), r.u8(), r.u8())
    }
}

data class MissionItemInt(
    val param1: Float,
    val param2: Float,
    val param3: Float,
    val param4: Float,
    val x: Int,
    val y: Int,
    val z: Float,
    val seq: Int,
    val command: Int,
    val targetSystem: Int,
    val targetComponent: Int,
    val frame: Int,
    val current: Int,
    val autocontinue: Int,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(37).f32(param1).f32(param2).f32(param3).f32(param4).i32(x).i32(y)
        .f32(z).u16(seq).u16(command).u8(targetSystem).u8(targetComponent).u8(frame).u8(current)
        .u8(autocontinue).bytes()

    companion object {
        const val ID = 73
        fun read(r: PayloadReader) = MissionItemInt(
            r.f32(), r.f32(), r.f32(), r.f32(), r.i32(), r.i32(), r.f32(), r.u16(), r.u16(),
            r.u8(), r.u8(), r.u8(), r.u8(), r.u8(),
        )
    }
}

data class VfrHud(
    val airspeed: Float,
    val groundspeed: Float,
    val alt: Float,
    val climb: Float,
    val heading: Int,
    val throttle: Int,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(20).f32(airspeed).f32(groundspeed).f32(alt).f32(climb).u16(heading)
        .u16(throttle).bytes()

    companion object {
        const val ID = 74
        fun read(r: PayloadReader) = VfrHud(r.f32(), r.f32(), r.f32(), r.f32(), r.i16(), r.u16())
    }
}

data class CommandLong(
    val targetSystem: Int,
    val targetComponent: Int,
    val command: Int,
    val confirmation: Int = 0,
    val param1: Float = 0f,
    val param2: Float = 0f,
    val param3: Float = 0f,
    val param4: Float = 0f,
    val param5: Float = 0f,
    val param6: Float = 0f,
    val param7: Float = 0f,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(33).f32(param1).f32(param2).f32(param3).f32(param4).f32(param5)
        .f32(param6).f32(param7).u16(command).u8(targetSystem).u8(targetComponent).u8(confirmation).bytes()

    companion object {
        const val ID = 76
        fun read(r: PayloadReader): CommandLong {
            val p = FloatArray(7) { r.f32() }
            val cmd = r.u16(); val ts = r.u8(); val tc = r.u8(); val conf = r.u8()
            return CommandLong(ts, tc, cmd, conf, p[0], p[1], p[2], p[3], p[4], p[5], p[6])
        }
    }
}

data class CommandAck(val command: Int, val result: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(3).u16(command).u8(result).bytes()

    companion object {
        const val ID = 77
    }
}

data class SetPositionTargetGlobalInt(
    val timeBootMs: Long,
    val latInt: Int,
    val lonInt: Int,
    val alt: Float,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val vz: Float = 0f,
    val afx: Float = 0f,
    val afy: Float = 0f,
    val afz: Float = 0f,
    val yaw: Float = 0f,
    val yawRate: Float = 0f,
    val typeMask: Int,
    val targetSystem: Int,
    val targetComponent: Int,
    val coordinateFrame: Int,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(53).u32(timeBootMs).i32(latInt).i32(lonInt).f32(alt).f32(vx).f32(vy)
        .f32(vz).f32(afx).f32(afy).f32(afz).f32(yaw).f32(yawRate).u16(typeMask).u8(targetSystem)
        .u8(targetComponent).u8(coordinateFrame).bytes()

    companion object {
        const val ID = 86
        fun read(r: PayloadReader) = SetPositionTargetGlobalInt(
            r.u32(), r.i32(), r.i32(), r.f32(), r.f32(), r.f32(), r.f32(), r.f32(), r.f32(), r.f32(),
            r.f32(), r.f32(), r.u16(), r.u8(), r.u8(), r.u8(),
        )
    }
}

data class BatteryStatus(
    val currentConsumedMah: Int,
    val energyConsumedHj: Int,
    val temperatureCdeg: Int,
    val voltagesMv: List<Int>,
    val currentBatteryCa: Int,
    val id: Int,
    val batteryFunction: Int,
    val type: Int,
    val batteryRemaining: Int,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload(): ByteArray {
        val w = PayloadWriter(36).i32(currentConsumedMah).i32(energyConsumedHj).u16(temperatureCdeg)
        for (i in 0 until 10) w.u16(voltagesMv.getOrElse(i) { 0xFFFF })
        return w.u16(currentBatteryCa).u8(id).u8(batteryFunction).u8(type).u8(batteryRemaining).bytes()
    }

    /** Sum of valid cell entries (UINT16_MAX marks unused cells). */
    val totalVoltageMv: Int? get() = voltagesMv.filter { it != 0xFFFF }.takeIf { it.isNotEmpty() }?.sum()

    companion object {
        const val ID = 147
        fun read(r: PayloadReader): BatteryStatus {
            val cc = r.i32(); val ec = r.i32(); val t = r.i16()
            val v = List(10) { r.u16() }
            return BatteryStatus(cc, ec, t, v, r.i16(), r.u8(), r.u8(), r.u8(), r.i8())
        }
    }
}

data class EkfStatusReport(
    val velocityVariance: Float,
    val posHorizVariance: Float,
    val posVertVariance: Float,
    val compassVariance: Float,
    val terrainAltVariance: Float,
    val flags: Int,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(22).f32(velocityVariance).f32(posHorizVariance).f32(posVertVariance)
        .f32(compassVariance).f32(terrainAltVariance).u16(flags).bytes()

    companion object {
        const val ID = 193
        fun read(r: PayloadReader) = EkfStatusReport(r.f32(), r.f32(), r.f32(), r.f32(), r.f32(), r.u16())
    }
}

data class HomePosition(val latitude: Int, val longitude: Int, val altitudeMm: Int) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(52).i32(latitude).i32(longitude).i32(altitudeMm)
        .f32(0f).f32(0f).f32(0f).f32(1f).f32(0f).f32(0f).f32(0f).f32(0f).f32(0f).f32(0f).bytes()

    companion object {
        const val ID = 242
        fun read(r: PayloadReader) = HomePosition(r.i32(), r.i32(), r.i32())
    }
}

data class StatusText(val severity: Int, val text: String) : MavMessage {
    override val msgId get() = ID
    override fun toPayload() = PayloadWriter(51).u8(severity).chars(text, 50).bytes()

    companion object {
        const val ID = 253
    }
}

/**
 * CAMERA_FOV_STATUS (271). lat/lon fields are degE7, alt fields mm AMSL. Image-centre fields
 * are INT32_MAX when the centre ray does not intersect the ground (or is unknown).
 */
data class CameraFovStatus(
    val timeBootMs: Long,
    val latCamera: Int,
    val lonCamera: Int,
    val altCamera: Int,
    val latImage: Int,
    val lonImage: Int,
    val altImage: Int,
    val q: FloatArray,
    val hfov: Float,
    val vfov: Float,
) : MavMessage {
    override val msgId get() = ID
    override fun toPayload(): ByteArray {
        val w = PayloadWriter(52).u32(timeBootMs).i32(latCamera).i32(lonCamera).i32(altCamera).i32(latImage)
            .i32(lonImage).i32(altImage)
        for (i in 0 until 4) w.f32(q.getOrElse(i) { 0f })
        return w.f32(hfov).f32(vfov).bytes()
    }

    override fun equals(other: Any?): Boolean = other is CameraFovStatus && other.timeBootMs == timeBootMs &&
        other.latImage == latImage && other.lonImage == lonImage && other.altImage == altImage &&
        other.latCamera == latCamera && other.lonCamera == lonCamera && other.q.contentEquals(q)

    override fun hashCode(): Int = arrayOf(timeBootMs, latImage, lonImage, altImage).contentHashCode()

    companion object {
        const val ID = 271
        const val INT32_UNKNOWN = Int.MAX_VALUE
        fun read(r: PayloadReader): CameraFovStatus {
            val t = r.u32(); val lc = r.i32(); val loc = r.i32(); val ac = r.i32()
            val li = r.i32(); val loi = r.i32(); val ai = r.i32()
            val q = FloatArray(4) { r.f32() }
            return CameraFovStatus(t, lc, loc, ac, li, loi, ai, q, r.f32(), r.f32())
        }
    }
}
