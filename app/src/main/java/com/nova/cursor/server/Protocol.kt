package com.nova.cursor.server

/** Wire format shared by the app (client) and the shell-privileged input server. */
object Protocol {
    /** "HCV1" */
    const val MAGIC = 0x48435631

    /** Frame: byte CMD_EVENT, int targetUid, int length, parceled MotionEvent. Reply: 1 byte (1 = injected). */
    const val CMD_EVENT = 1

    /** Frame: byte CMD_QUIT. The server exits. */
    const val CMD_QUIT = 2

    /** Frame: byte CMD_PING. Reply: 1 byte. */
    const val CMD_PING = 3

    const val SERVER_CLASS = "com.nova.cursor.server.InputServer"
    const val LOG_PATH = "/data/local/tmp/hybridcursor.log"
}
