package org.hft.experiments.ouch;

import java.nio.ByteBuffer;
import java.util.HexFormat;

/** Independent literal wire specimens transcribed from Nasdaq v1.05 offsets. NEVER call the encoder. */
final class Golden {
    static final String O = """
            4f 00000065 42 00000064 5445535420202020 0000000000263928
            30 59 50 4e 4e 4e31 20202020 20202020 20202020 0000
            """;
    static final String X = "58 00000065 00000000 0000";
    static final String REQUEST_U = """
            55 00000065 00000066 00000078 0000000000263928 30 59 4e
            5231 20202020 20202020 20202020 0000
            """;
    static final String A = """
            41 0000000000000001 00000065 42 00000064 5445535420202020
            0000000000263928 30 59 00000000000003e9 50 4e 4e 4c
            4e31 20202020 20202020 20202020 0000
            """;
    static final String E40 = "45 0000000000000002 00000065 00000028 0000000000263928 52 00000000000001f5 0000";
    static final String E20 = "45 0000000000000003 00000065 00000014 0000000000263928 52 00000000000001f6 0000";
    static final String C40 = "43 0000000000000004 00000065 00000028 55 0000";
    static final String U = """
            55 0000000000000003 00000065 00000066 42 00000050 5445535420202020
            0000000000263928 30 59 00000000000003ea 50 4e 4e 4c
            5231 20202020 20202020 20202020 0000
            """;
    static final String J = "4a 0000000000000005 00000065 0013 4e31 20202020 20202020 20202020 0000";
    static final String P = "50 0000000000000003 00000065 0000";
    static final String I = "49 0000000000000003 00000065 0000";
    static final String B = "42 0000000000000005 00000065 00000000000001f6 45 4e31 20202020 20202020 20202020 0000";

    static ByteBuffer bytes(String hex) { return ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", ""))); }
    static ByteBuffer integer(String source, int offset, long value) { return bytes(source).putInt(offset, (int) value); }
    static ByteBuffer character(String source, int offset, char value) { return bytes(source).put(offset, (byte) value); }
    private Golden() { }
}
