package com.nova.cursor.server

/** Wire format shared by the app (client) and the shell-privileged input server. */
object Protocol {
    /** "HCV3". A server speaking another version refuses the handshake and gets replaced. */
    const val MAGIC = 0x48435633

    /** Frame: byte CMD_EVENT, int length, [Wire] frame. Reply: see ACK_*. */
    const val CMD_EVENT = 1

    /** Frame: byte CMD_QUIT. The server exits. */
    const val CMD_QUIT = 2

    /** Frame: byte CMD_PING. Reply: 1 byte. */
    const val CMD_PING = 3

    /** Reply to CMD_EVENT. ACK_ERROR is followed by a UTF string with the reason. */
    const val ACK_OK = 1
    const val ACK_REFUSED = 0
    const val ACK_ERROR = 2
    const val ACK_BAD_FRAME = 3

    /**
     * Every injected event carries deviceId = DEVICE_BASE + generation (0..255). Real devices never
     * use these ids, so the overlay can recognise an injected event that came back to it.
     */
    const val DEVICE_BASE = 0x484300

    fun isInjected(deviceId: Int) = (deviceId and 0xFFFF00) == DEVICE_BASE
    fun generationOf(deviceId: Int) = deviceId and 0xFF

    const val SERVER_CLASS = "com.nova.cursor.server.InputServer"
    const val LOG_PATH = "/data/local/tmp/hybridcursor.log"
}
