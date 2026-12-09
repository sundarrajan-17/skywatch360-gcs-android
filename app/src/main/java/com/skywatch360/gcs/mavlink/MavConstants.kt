package com.skywatch360.gcs.mavlink

object MavType {
    const val GCS = 6
    const val CAMERA = 30
    const val GIMBAL = 26
}

object MavAutopilot {
    const val ARDUPILOTMEGA = 3
    const val INVALID = 8
}

object MavComp {
    const val AUTOPILOT1 = 1
    const val CAMERA = 100
    const val MISSIONPLANNER = 190
}

object MavModeFlag {
    const val CUSTOM_MODE_ENABLED = 1
    const val SAFETY_ARMED = 128
}

object MavCmd {
    const val NAV_WAYPOINT = 16
    const val NAV_LOITER_UNLIM = 17
    const val NAV_LOITER_TIME = 19
    const val NAV_RETURN_TO_LAUNCH = 20
    const val NAV_LAND = 21
    const val NAV_TAKEOFF = 22
    const val DO_SET_MODE = 176
    const val DO_CHANGE_SPEED = 178
    const val DO_MOTOR_TEST = 209
    const val COMPONENT_ARM_DISARM = 400
    const val SET_MESSAGE_INTERVAL = 511

    fun name(cmd: Int): String = when (cmd) {
        NAV_WAYPOINT -> "WAYPOINT"
        NAV_LOITER_UNLIM -> "LOITER_UNLIM"
        NAV_LOITER_TIME -> "LOITER_TIME"
        NAV_RETURN_TO_LAUNCH -> "RTL"
        NAV_LAND -> "LAND"
        NAV_TAKEOFF -> "TAKEOFF"
        DO_SET_MODE -> "DO_SET_MODE"
        DO_CHANGE_SPEED -> "DO_CHANGE_SPEED"
        DO_MOTOR_TEST -> "MOTOR_TEST"
        COMPONENT_ARM_DISARM -> "ARM_DISARM"
        SET_MESSAGE_INTERVAL -> "SET_MESSAGE_INTERVAL"
        else -> "CMD_$cmd"
    }
}

object MavResult {
    const val ACCEPTED = 0
    const val TEMPORARILY_REJECTED = 1
    const val DENIED = 2
    const val UNSUPPORTED = 3
    const val FAILED = 4
    const val IN_PROGRESS = 5
    const val CANCELLED = 6
}

object MavFrameType {
    const val GLOBAL = 0
    const val MISSION = 2
    const val GLOBAL_RELATIVE_ALT = 3
    const val GLOBAL_RELATIVE_ALT_INT = 6
}

object PositionTargetMask {
    /** Use position only: ignore velocity (0x38), acceleration (0x1C0), yaw (0x400) and yaw rate (0x800). */
    const val POSITION_ONLY = 0x0DF8
}

object SysStatusSensor {
    const val GPS = 1L shl 5
    const val AHRS = 1L shl 21
}

object EkfFlags {
    const val VELOCITY_HORIZ = 2
    const val POS_HORIZ_ABS = 16
    const val CONST_POS_MODE = 128
    const val UNINITIALIZED = 1024
    const val GPS_GLITCHING = 32768

    fun navigationUsable(flags: Int): Boolean =
        flags and VELOCITY_HORIZ != 0 && flags and POS_HORIZ_ABS != 0 &&
            flags and CONST_POS_MODE == 0 && flags and UNINITIALIZED == 0 && flags and GPS_GLITCHING == 0
}

/** ArduCopter custom_mode numbers (ArduCopter/mode.h). */
enum class CopterMode(val number: Long) {
    STABILIZE(0), ACRO(1), ALT_HOLD(2), AUTO(3), GUIDED(4), LOITER(5), RTL(6), CIRCLE(7), LAND(9),
    DRIFT(11), SPORT(13), FLIP(14), AUTOTUNE(15), POSHOLD(16), BRAKE(17), THROW(18), AVOID_ADSB(19),
    GUIDED_NOGPS(20), SMART_RTL(21), FLOWHOLD(22), FOLLOW(23), ZIGZAG(24), SYSTEMID(25), AUTOROTATE(26),
    AUTO_RTL(27);

    companion object {
        fun fromNumber(n: Long): CopterMode? = entries.firstOrNull { it.number == n }
        fun label(n: Long?): String = if (n == null || n < 0) "—" else fromNumber(n)?.name ?: "MODE $n"
    }
}

object GpsFix {
    fun label(fix: Int): String = when (fix) {
        0 -> "NO GPS"
        1 -> "NO FIX"
        2 -> "2D"
        3 -> "3D"
        4 -> "DGPS"
        5 -> "RTK FLT"
        6 -> "RTK FIX"
        else -> "FIX $fix"
    }
}
