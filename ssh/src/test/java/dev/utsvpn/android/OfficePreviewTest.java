package dev.utsvpn.android;

import static org.junit.Assert.*;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class OfficePreviewTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();

    private File archive(String... parts) throws Exception {
        File file = root.newFile();
        try (var out = new ZipOutputStream(new FileOutputStream(file))) {
            for (int i = 0; i < parts.length; i += 2) {
                out.putNextEntry(new ZipEntry(parts[i]));
                out.write(parts[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return file;
    }

    @Test public void wordParagraphsAndEntities() throws Exception {
        var doc = archive("word/document.xml", "<w:document xmlns:w='urn:test'><w:p><w:r>"
                + "<w:t>实验 &amp; </w:t><w:t>分析</w:t></w:r></w:p><w:p><w:t>第二行</w:t></w:p></w:document>");
        assertEquals("实验 & 分析\n第二行\n", OfficePreview.read(doc, "a.docx").text());
    }

    @Test public void slideNumbersAreNumeric() throws Exception {
        var doc = archive("ppt/slides/slide10.xml", "<p><t>last</t></p>",
                "ppt/slides/slide2.xml", "<p><t>first</t></p>");
        String result = OfficePreview.read(doc, "a.pptx").text();
        assertTrue(result.contains("first"));
        assertTrue(result.indexOf("first") < result.indexOf("last"));
    }

    @Test public void spreadsheetStringsInlineAndCachedFormulaValue() throws Exception {
        var doc = archive("xl/sharedStrings.xml", "<sst><si><r><t>单</t></r><r><t>元格</t></r></si></sst>",
                "xl/worksheets/sheet1.xml", "<worksheet><row><c r='A1' t='s'><v>0</v></c>"
                + "<c r='B1' t='inlineStr'><is><t>结果</t></is></c>"
                + "<c r='C1'><f>1+1</f><v>2</v></c></row></worksheet>");
        String result = OfficePreview.read(doc, "a.xlsx").text();
        assertTrue(result.contains("A1  单元格"));
        assertTrue(result.contains("B1  结果"));
        assertTrue(result.contains("C1  2"));
        assertFalse(result.contains("1+1"));
    }

    @Test public void zipListsNamesOnly() throws Exception {
        File doc = archive("文件/hello.txt", "private contents");
        String result = OfficePreview.read(doc, "a.zip").text();
        assertTrue(result.contains("文件/hello.txt"));
        assertFalse(result.contains("private contents"));
    }

    @Test public void invalidAndOversizeDocuments() throws Exception {
        assertThrows(IOException.class, () -> OfficePreview.read(root.newFile(), "bad.pdf.zip"));
        assertThrows(IOException.class, () -> OfficePreview.read(archive("x", "y"), "bad.docx"));
        File large = root.newFile();
        try (var out = new ZipOutputStream(new FileOutputStream(large))) {
            out.putNextEntry(new ZipEntry("word/document.xml"));
            byte[] block = new byte[65536];
            for (int i = 0; i < 200; i++) out.write(block);
        }
        assertThrows(IOException.class, () -> OfficePreview.read(large, "large.docx"));
    }

    @Test public void refusesDoctype() throws Exception {
        File doc = archive("word/document.xml", "<!DOCTYPE p><p><t>no</t></p>");
        assertThrows(Exception.class, () -> OfficePreview.read(doc, "bad.docx"));
    }
}
