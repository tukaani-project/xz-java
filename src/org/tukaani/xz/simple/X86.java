// SPDX-License-Identifier: 0BSD
// SPDX-FileCopyrightText: The XZ for Java authors and contributors
// SPDX-FileContributor: Lasse Collin <lasse.collin@tukaani.org>
// SPDX-FileContributor: Igor Pavlov <https://7-zip.org/>

package org.tukaani.xz.simple;

import org.tukaani.xz.common.ByteArrayView;

// BCJ filter for x86 instructions
public final class X86 implements SimpleFilter {
    public static final int ALIGNMENT = 1;

    private final boolean isEncoder;
    private int pos;

    // prevMask tracks which of the previous three bytes were 0xE8/0xE9
    // (excluding bytes belonging to converted addresses). For example,
    // if prevMask is 4, then the previous byte was 0xE8/0xE9 and the
    // two bytes before that were not. If prevMask is 7, then the three
    // previous bytes were all 0xE8/0xE9.
    private int prevMask = 0;

    // Test if the lowest 8 bits of b equal 0 or 255.
    private static boolean test86MSByte(int b) {
        return ((b + 1) & 0xFE) == 0;
    }

    public X86(boolean isEncoder, int startPos) {
        this.isEncoder = isEncoder;

        // In the five-byte-long "CALL rel32" and "JMP rel32" instructions
        // the displacement is relative to the next instruction.
        pos = startPos + 5;
    }

    @Override
    public int code(byte[] buf, int off, int len) {
	// prevMask is updated only when needed. The current prevMask value
	// is correct for buf[prevPos].
        int prevPos = off;
        int end = off + len - 5;
        int i;

        for (i = off; i <= end; ++i) {
            // Look for CALL (0xE8) or JMP (0xE9).
            //
            // We have at least five bytes of input available, so we could
            // compare multiple bytes before checking for i <= end again.
            // With OpenJDK 26 on x86-64, the effect on performance was mixed,
            // so let's keep this simple.
            if ((buf[i] & 0xFE) != 0xE8)
                continue;

            // Calculate the distance from the previous CALL/JMP candidate
            // and shift the bits in prevMask by that amount. Only the
            // the lowest four bits might have been set, so if the
            // distance is greater than 3, then the result is zero.
            prevPos = i - prevPos;
            prevMask = prevPos > 3 ? 0 : prevMask >>> prevPos;
            prevPos = i;

            // Convert only if the CALL/JMP displacement is +/-16 MiB,
            // that is, the most significant byte is 0x00 or 0xFF, and
            //   - we haven't skipped any CALL/JMP candidates in the
            //     previous three bytes (prevMask == 0), or
            //   - we have skipped exactly one candidate in the previous
            //     three bytes (prevMask has exactly one bit set), and
            //     the byte protected by prevMask isn't 0x00 or 0xFF.
            if (test86MSByte(buf[i + 4]) && (prevMask == 0
                    || (prevMask <= 4 && prevMask != 3
                        && !test86MSByte(buf[i + 1 + (prevMask >>> 1)])))) {
                int src = ByteArrayView.getIntLE(buf, i + 1);

                int pc = pos + i - off;
                if (!isEncoder)
                    pc = 0 - pc;

                int dest = src + pc;

                if (prevMask != 0) {
                    // Ensure that the protected byte doesn't become
                    // 0x00 or 0xFF. This only works if the original
                    // byte in src isn't 0x00/0xFF.
                    int j = (prevMask & 6) << 2;
                    if (test86MSByte(dest >>> j)) {
                        dest ^= (0x100 << j) - 1;
                        dest += pc;
                        assert(!test86MSByte(dest >>> j));
                    }
                }

                // Sign extend bit 24 to bits [31:24].
                dest <<= 7;
                dest >>= 7;

                ByteArrayView.setIntLE(buf, i + 1, dest);
                i += 4;
            } else {
                // Mark that there was 0xE8 or 0xE9 in buf[i]
                // and that the byte at buf[i + 4] is protected.
                prevMask |= 1 << 3;
            }
        }

        // Update prevMask to match the number of filtered bytes.
        // This way we don't need to preserve a variant of prevPos
        // across calls to this method.
        prevPos = i - prevPos;
        prevMask = prevPos > 3 ? 0 : prevMask >>> prevPos;

        i -= off;
        pos += i;
        return i;
    }
}
