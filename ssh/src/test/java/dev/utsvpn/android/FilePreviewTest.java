package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;

public class FilePreviewTest {
    @Test public void boundedTextToleratesSplitCharacters() {
        byte[] prefix = new byte[FilePreview.TEXT_LIMIT + 1];
        Arrays.fill(prefix, (byte)'a');
        prefix[prefix.length - 2] = (byte) 0xe4;
        prefix[prefix.length - 1] = (byte) 0xb8;
        var head = FilePreview.decode(prefix, false);
        assertEquals(FilePreview.TEXT_LIMIT - 1, head.text().length());
        assertTrue(head.note().contains(text("First", "开头")));

        byte[] tail = "中文日志\n最后一行".getBytes(StandardCharsets.UTF_8);
        var end = FilePreview.decode(Arrays.copyOfRange(tail, 1, tail.length), true);
        assertEquals("文日志\n最后一行", end.text());
        assertTrue(end.note().contains(text("Last", "末尾")));
    }

    @Test public void emptyBinaryAndInvalidText() {
        assertEquals("", FilePreview.decode(new byte[0], false).text());
        assertNull(FilePreview.decode(new byte[]{1,0,2}, false).text());
        assertNull(FilePreview.decode(new byte[]{(byte)0xff}, false).text());
    }
}
