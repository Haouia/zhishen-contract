package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import java.io.ByteArrayInputStream;
import static org.junit.jupiter.api.Assertions.*;

class DocxParserTest {
    private static final String MIME="application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private final DocxParser parser;
    DocxParserTest() throws Exception {
        var mapper=new ObjectMapper();parser=new DocxParser(mapper,new ContractTextNormalizer(mapper));
    }
    private byte[] document(String first,String second) throws Exception {
        try(var doc=new XWPFDocument();var out=new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText(first);
            var table=doc.createTable(1,2);
            table.getRow(0).getCell(0).setText(second);
            table.getRow(0).getCell(1).setText("验收完成");
            doc.write(out);return out.toByteArray();
        }
    }
    private byte[] addEntry(byte[] source,String name,String value) throws Exception {
        try(var out=new ByteArrayOutputStream();var zip=new ZipOutputStream(out);var input=new ZipInputStream(new ByteArrayInputStream(source))) {
            ZipEntry entry;while((entry=input.getNextEntry())!=null) {
                zip.putNextEntry(new ZipEntry(entry.getName()));input.transferTo(zip);zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry(name));zip.write(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
            zip.finish();return out.toByteArray();
        }
    }
    @Test void keepsParagraphAndTableOrder() throws Exception {
        var parsed=parser.parse(document("第一条  付款时间", "第二条"),"虚构合同.docx",MIME);
        assertEquals("第一条 付款时间\n第二条 | 验收完成",parsed.content());
        assertEquals(64,parsed.sha256().length());
    }
    @Test void rejectsWrongTypeAndCorruptPackage() throws Exception {
        byte[] source=document("虚构正文","表格内容");
        assertEquals(415,assertThrows(ApiException.class,()->parser.parse(source,"合同.docx","text/plain")).status);
        assertEquals(422,assertThrows(ApiException.class,()->parser.parse(source,"合同.docm",MIME)).status);
        assertEquals(422,assertThrows(ApiException.class,()->parser.parse("NOT ZIP".getBytes(),"合同.docx",MIME)).status);
    }
    @Test void rejectsUnsupportedPartsAndExternalRelationships() throws Exception {
        byte[] source=document("虚构正文","表格内容");
        assertEquals(422,assertThrows(ApiException.class,()->parser.parse(addEntry(source,"word/media/image.png","x"),"合同.docx",MIME)).status);
        String rel="<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId99\" Target=\"https://example.invalid/a\" TargetMode=\"External\" Type=\"x\"/></Relationships>";
        assertEquals(422,assertThrows(ApiException.class,()->parser.parse(addEntry(source,"word/_rels/extra.rels",rel),"合同.docx",MIME)).status);
        assertEquals(422,assertThrows(ApiException.class,()->parser.parse(addEntry(source,"word/_rels/extra.rels",rel.replace(" TargetMode=\"External\"","")),"合同.docx",MIME)).status);
        assertEquals(422,assertThrows(ApiException.class,()->parser.parse(addEntry(source,"word/extra.xml","<!DOCTYPE a [<!ENTITY x SYSTEM 'file:///secret'>]><a>&x;</a>"),"合同.docx",MIME)).status);
        assertEquals(422,assertThrows(ApiException.class,()->parser.parse(addEntry(source,"word/vbaProject.bin","macro"),"合同.docx",MIME)).status);
    }
    @Test void rejectsBodyLimitsBeforePersisting() throws Exception {
        var error=assertThrows(ApiException.class,()->parser.parse(document("a".repeat(6001),"x"),"合同.docx",MIME));
        assertEquals("CONTENT_UNSUPPORTED",error.code);
    }
    @Test void rejectsZipBombAndEntryCount() throws Exception {
        byte[] source=document("虚构正文","表格内容");
        byte[] bomb=addEntry(source,"word/repeated.xml","a".repeat(1_000_000));
        assertEquals(422,assertThrows(ApiException.class,()->parser.parse(bomb,"合同.docx",MIME)).status);
        try(var out=new ByteArrayOutputStream();var zip=new ZipOutputStream(out);var input=new ZipInputStream(new ByteArrayInputStream(source))) {
            ZipEntry entry;while((entry=input.getNextEntry())!=null) {
                zip.putNextEntry(new ZipEntry(entry.getName()));input.transferTo(zip);zip.closeEntry();
            }
            for(int i=0;i<201;i++){zip.putNextEntry(new ZipEntry("extra/"+i));zip.write('x');zip.closeEntry();}
            zip.finish();
            assertEquals(422,assertThrows(ApiException.class,()->parser.parse(out.toByteArray(),"合同.docx",MIME)).status);
        }
    }
}
