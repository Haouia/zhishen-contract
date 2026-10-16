package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xwpf.usermodel.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import java.io.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;

/** Only a small, text-only DOCX subset is accepted; omitted body content is a failure. */
@Component
public class DocxParser {
    public record Parsed(String content,String sha256,String name,byte[] bytes) {}
    private static final String MIME="application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private final ContractTextNormalizer normalizer;
    private final int maxFile,maxEntry,maxTotal,maxEntries;
    private final double minRatio;
    private final long maxNanos;

    public DocxParser(ObjectMapper mapper,ContractTextNormalizer normalizer) throws Exception {
        this.normalizer=normalizer;
        try(var in=new ClassPathResource("spec/review-contract.json").getInputStream()) {
            var limits=mapper.readTree(in).path("limits");
            maxFile=limits.path("file_bytes").asInt();maxEntry=limits.path("zip_entry_bytes").asInt();
            maxTotal=limits.path("zip_total_bytes").asInt();maxEntries=limits.path("zip_entries").asInt();
            minRatio=limits.path("min_inflate_ratio").asDouble();
            maxNanos=Duration.ofSeconds(limits.path("parse_seconds").asLong()).toNanos();
        }
    }

    private static ApiException invalid(String reason) {return new ApiException(422,"DOCX_INVALID",reason);}
    public Parsed parse(byte[] bytes,String filename,String contentType) {
        long started=System.nanoTime();
        if(bytes==null||bytes.length>maxFile)throw new ApiException(413,"FILE_TOO_LARGE","DOCX 文件必须在 2 MiB 以内");
        if(bytes.length<4)throw invalid("DOCX 文件为空或不是 ZIP 文档");
        if(filename==null||filename.isBlank()||filename.codePointCount(0,filename.length())>255
                ||filename.chars().anyMatch(c->c<32||c==127||c=='/'||c=='\\')
                ||!filename.toLowerCase(Locale.ROOT).endsWith(".docx"))throw invalid("只支持文件名合法的 .docx 文档");
        if(!Set.of(MIME,"application/octet-stream").contains(contentType))throw new ApiException(415,"DOCX_TYPE_UNSUPPORTED","文件 MIME 类型不支持 DOCX");
        if(bytes[0]!='P'||bytes[1]!='K'||bytes[2]!=3||bytes[3]!=4)throw invalid("DOCX 文件头不是 ZIP 文档");
        try {
            inspectZip(bytes);
            List<String> paragraphs=new ArrayList<>();
            try(var document=new XWPFDocument(new ByteArrayInputStream(bytes))) {
                for(var element:document.getBodyElements()) {
                    if(element instanceof XWPFParagraph p)paragraphs.add(p.getText());
                    else if(element instanceof XWPFTable table)for(var row:table.getRows()) {
                        var cells=new ArrayList<String>();
                        for(var cell:row.getTableCells())cells.add(cell.getText());
                        paragraphs.add(String.join(" | ",cells));
                    }
                }
            }
            String content=String.join("\n",normalizer.normalizeParagraphs(paragraphs));
            if(System.nanoTime()-started>maxNanos)throw invalid("DOCX 解析超过 5 秒目标，请使用更短的纯文本文件");
            String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return new Parsed(content,sha,filename,bytes);
        } catch(ApiException e) {throw e;}
        catch(Exception e) {throw invalid("DOCX 损坏、加密或包含不支持的内容");}
    }

    private void inspectZip(byte[] bytes) throws Exception {
        Set<String> names=new HashSet<>();int entries=0,total=0;boolean main=false,types=false,rootRels=false;
        try(var zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;byte[] buffer=new byte[8192];
            while((entry=zip.getNextEntry())!=null) {
                String name=entry.getName();String lower=name.toLowerCase(Locale.ROOT);
                if(++entries>maxEntries||name.startsWith("/")||name.contains("\\")
                        ||Arrays.asList(name.split("/",-1)).contains("..")||!names.add(lower))
                    throw invalid("DOCX ZIP 条目数量、名称或重复项不合法");
                if(!entry.isDirectory()&&!lower.endsWith(".xml")&&!lower.endsWith(".rels"))
                    throw invalid("DOCX 包含不支持的非文本部件");
                if(lower.startsWith("word/header")||lower.startsWith("word/footer")
                        ||lower.startsWith("word/footnotes")||lower.startsWith("word/endnotes")
                        ||lower.startsWith("word/comments")||lower.startsWith("word/embeddings")
                        ||lower.startsWith("word/activex")||lower.startsWith("word/media")
                        ||lower.startsWith("word/charts")||lower.startsWith("word/diagrams")
                        ||lower.startsWith("customxml/")||lower.contains("vbaproject")||lower.endsWith(".bin"))
                    throw invalid("DOCX 包含不支持的图片、嵌入对象、批注或宏");
                if(name.equals("word/document.xml"))main=true;
                if(name.equals("[Content_Types].xml"))types=true;
                if(name.equals("_rels/.rels"))rootRels=true;
                int size=0;ByteArrayOutputStream xml=lower.endsWith(".xml")||lower.endsWith(".rels")?new ByteArrayOutputStream():null;
                for(int n;(n=zip.read(buffer))!=-1;) {
                    size+=n;total+=n;
                    if(size>maxEntry||total>maxTotal)throw invalid("DOCX 解压内容超过限制");
                    if(xml!=null)xml.write(buffer,0,n);
                }
                long compressed=entry.getCompressedSize();
                if(size>0&&compressed>0&&((double)compressed/size)<minRatio)
                    throw invalid("DOCX 压缩率异常");
                if(xml!=null)inspectXml(xml.toByteArray(),name);
                zip.closeEntry();
            }
        }
        if(!main||!types||!rootRels)throw invalid("DOCX 缺少必要的 Word 文档部件");
    }

    private void inspectXml(byte[] bytes,String entryName) throws Exception {
        var factory=SAXParserFactory.newInstance();factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd",false);
        var reader=factory.newSAXParser().getXMLReader();
        reader.setEntityResolver((publicId,systemId)->{throw new SAXException("External entity rejected");});
        reader.setErrorHandler(new DefaultHandler() {
            @Override public void error(SAXParseException e) throws SAXException {throw e;}
            @Override public void fatalError(SAXParseException e) throws SAXException {throw e;}
        });
        var handler=new DefaultHandler() {
            boolean mainType=false;
            @Override public void startElement(String uri,String localName,String qName,Attributes attributes) throws SAXException {
                if(Set.of("txbxContent","altChunk","ins","del","moveFrom","moveTo","object","pict",
                        "sdt","fldSimple","instrText","subDoc","drawing","oMath","oMathPara")
                        .contains(localName))throw new SAXException("Unsupported Word content");
                for(int i=0;i<attributes.getLength();i++) {
                    String key=attributes.getLocalName(i),value=attributes.getValue(i);
                    if("TargetMode".equals(key)&&"External".equalsIgnoreCase(value))throw new SAXException("External relationship");
                    if("Target".equals(key)&&(value.startsWith("//")||value.matches("(?i)^[a-z][a-z0-9+.-]*:.*")))
                        throw new SAXException("Remote relationship");
                    if(value.toLowerCase(Locale.ROOT).contains("macroenabled")||value.toLowerCase(Locale.ROOT).contains("vbaproject"))
                        throw new SAXException("Macro content type");
                }
                if(entryName.equals("[Content_Types].xml")&&"Override".equals(localName)
                        &&"/word/document.xml".equals(attributes.getValue("PartName"))
                        &&"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml".equals(attributes.getValue("ContentType")))
                    mainType=true;
            }
        };
        reader.setContentHandler(handler);reader.parse(new InputSource(new ByteArrayInputStream(bytes)));
        if(entryName.equals("[Content_Types].xml")&&!handler.mainType)throw invalid("DOCX 主文档内容类型不支持");
    }
}
