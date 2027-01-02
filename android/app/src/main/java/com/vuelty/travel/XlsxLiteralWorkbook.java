package com.vuelty.travel;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.*;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/** Bounded local XLSX container reader/writer. Deliberately never evaluates a formula. */
final class XlsxLiteralWorkbook {
    static final int MAX_INPUT = 16 * 1024 * 1024;
    static final int MAX_PART = 8 * 1024 * 1024;
    static final long MAX_EXPANDED = 64L * 1024 * 1024;
    static final int MAX_ENTRIES = 512;
    static final int MAX_ROWS = 500;
    static final long MAX_CHARS = 2_000_000L;
    private static final String S = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String P = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final Pattern CELL = Pattern.compile("([A-Z]{1,3})([1-9][0-9]{0,5})");
    private static final String CT = "http://schemas.openxmlformats.org/package/2006/content-types";
    private static final String CORE = "http://schemas.openxmlformats.org/package/2006/metadata/core-properties";
    private static final String APP = "http://schemas.openxmlformats.org/officeDocument/2006/extended-properties";
    private static final String CUSTOM = "http://schemas.openxmlformats.org/officeDocument/2006/custom-properties";
    private static final String THEME = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final Set<String> SAFE_FUNCTIONS = new HashSet<>(Arrays.asList(
        "SUM","SUMIF","SUMIFS","COUNT","COUNTA","COUNTIF","COUNTIFS","AVERAGE","AVERAGEIF","AVERAGEIFS",
        "MIN","MAX","MINIFS","MAXIFS","ROUND","ROUNDUP","ROUNDDOWN","ABS","INT","MOD","IF","IFS","IFERROR",
        "IFNA","AND","OR","NOT","ISBLANK","ISNUMBER","ISTEXT","LEN","TRIM","LEFT","RIGHT","MID","LOWER","UPPER",
        "CONCAT","CONCATENATE","TEXTJOIN","TEXT","VALUE","DATE","TIME","DATEVALUE","TIMEVALUE","YEAR","MONTH","DAY",
        "HOUR","MINUTE","SECOND","INDEX","MATCH","XMATCH","XLOOKUP","VLOOKUP","HLOOKUP","LOOKUP","CHOOSE","FILTER",
        "SORT","SORTBY","UNIQUE","SEQUENCE","ROWS","COLUMNS"));
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");
    private static final Pattern REF = Pattern.compile("\\$?[A-Za-z]{1,3}\\$?[1-9][0-9]{0,6}");
    private static final Pattern NUMBER = Pattern.compile("[0-9]+(?:\\.[0-9]+)?(?:[Ee][+-]?[0-9]+)?");
    private static final Map<String,List<String>> HEADERS = new LinkedHashMap<>();
    static {
        HEADERS.put("Trip", words("trip_uid,title,start_date,end_date,destination,traveler_count,budget_amount,currency,selected_scenario,schema_version"));
        HEADERS.put("Vuelty Sync", words("schema_version,trip_uid,event_uid,start_date,start_time,start_tz,end_date,end_time,end_tz,title,category,color_hex,city,location,notes,status,time_precision,scenario,include_default,revision,activity_type,start_offset,end_offset,locked,deleted"));
        HEADERS.put("Stays",words("schema_version,trip_uid,stay_uid,check_in,check_out,city,area,scenario,status,revision,deleted"));
        HEADERS.put("Budget",words("schema_version,trip_uid,budget_uid,category,title,quantity,unit_price,currency,exchange_rate_ils,actual_amount,status,revision,deleted"));
        HEADERS.put("Checklist",words("schema_version,trip_uid,check_uid,title,status,scenario,due_date,notes,revision,deleted"));
    }
    private static List<String> words(String csv) { return Collections.unmodifiableList(Arrays.asList(csv.split(","))); }
    static List<String> headers(String name) { return HEADERS.get(name); }
    private static final List<String> LODGING_HEADERS=words("schema_version,trip_uid,stay_uid,check_in,check_out,city,area,scenario,status,revision,deleted,lodging_name,lodging_address,lodging_reference");
    private static boolean validHeaders(String name,List<String> header){
        return HEADERS.get(name).equals(header)||name.equals("Stays")&&LODGING_HEADERS.equals(header);
    }

    static final class Table {
        final List<String> header;
        final List<List<String>> rows;
        Table(List<String> header,List<List<String>> rows) {
            this.header=Collections.unmodifiableList(new ArrayList<>(header));
            List<List<String>> copy=new ArrayList<>();
            for(List<String> row:rows) copy.add(Collections.unmodifiableList(new ArrayList<>(row)));
            this.rows=Collections.unmodifiableList(copy);
        }
    }
    static final class Parsed {
        final String sourceSha256;
        final Map<String,Table> tables;
        private final Map<String,byte[]> parts;
        private final Map<String,String> sheetPaths;
        final boolean dependentFormulaOrName;
        private final boolean manualCalculation;
        private Parsed(String sha,Map<String,Table> tables,Map<String,byte[]> parts,Map<String,String> paths,
                       boolean dependentFormulaOrName,boolean manualCalculation) {
            this.sourceSha256=sha; this.tables=Collections.unmodifiableMap(tables); this.parts=parts;
            this.sheetPaths=paths; this.dependentFormulaOrName=dependentFormulaOrName;
            this.manualCalculation=manualCalculation;
        }
    }
    private static void require(boolean ok,String message) throws IOException {
        if(!ok) throw new IOException(message);
    }
    static String sha256(byte[] bytes) {
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder s=new StringBuilder(64);
            for(byte b:digest) s.append(String.format(Locale.ROOT,"%02x",b&255));
            return s.toString();
        } catch(java.security.NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static boolean safePath(String name) {
        if(name==null||name.isEmpty()||name.startsWith("/")||name.contains("\\")||name.contains(":")||name.contains("%")||name.contains("?")||name.contains("#")||name.contains("\u0000")) return false;
        String[] components=name.split("/",-1);
        for(int i=0;i<components.length;i++) {
            String component=components[i];
            if(component.equals(".")||component.equals("..")||component.isEmpty() && i!=components.length-1) return false;
        }
        return true;
    }

    private static Map<String,byte[]> unzip(byte[] bytes) throws IOException {
        require(bytes!=null&&bytes.length>0&&bytes.length<=MAX_INPUT,"XLSX input size");
        Map<String,byte[]> parts=new LinkedHashMap<>(); Set<String> seen=new HashSet<>();
        long total=0; int count=0;
        try(ZipInputStream in=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while((entry=in.getNextEntry())!=null) {
                String name=entry.getName();
                require(++count<=MAX_ENTRIES&&safePath(name)&&seen.add(name.toLowerCase(Locale.ROOT)),"Unsafe ZIP entry");
                String lower=name.toLowerCase(Locale.ROOT);
                require(!lower.contains("vbaproject")&&!lower.startsWith("xl/externallinks/")&&
                    !lower.startsWith("xl/activex/")&&!lower.startsWith("xl/embeddings/")&&
                    !lower.equals("xl/connections.xml")&&!lower.endsWith(".bin")&&
                    !lower.startsWith("_xmlsignatures/"),"Unsupported active or signed workbook");
                if(entry.isDirectory()){ in.closeEntry(); continue; }
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buffer=new byte[8192]; int read;
                while((read=in.read(buffer))!=-1) {
                    total+=read;
                    require(out.size()+read<=MAX_PART&&total<=MAX_EXPANDED,"Expanded ZIP limit");
                    out.write(buffer,0,read);
                }
                byte[] part=out.toByteArray();
                if(lower.endsWith(".xml")||lower.endsWith(".rels")) xmlText(part);
                parts.put(name,part);
                in.closeEntry();
            }
        }
        require(parts.containsKey("[Content_Types].xml")&&parts.containsKey("xl/workbook.xml")&&
            parts.containsKey("xl/_rels/workbook.xml.rels")&&parts.containsKey("_rels/.rels"),"Unsupported XLSX layout");
        return parts;
    }

    private static String xmlText(byte[] bytes) throws IOException {
        require(bytes.length<=MAX_PART,"XML size");
        String text;
        try { text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch(CharacterCodingException e) { throw new IOException("XML must be UTF-8",e); }
        if(text.startsWith("\uFEFF")) text=text.substring(1);
        String upper=text.toUpperCase(Locale.ROOT);
        require(!upper.contains("<!DOCTYPE")&&!upper.contains("<!ENTITY")&&!text.contains("\u0000"),"Unsafe XML declaration");
        Matcher enc=Pattern.compile("(?i)<\\?xml[^?]*encoding\\s*=\\s*['\"]([^'\"]+)['\"]").matcher(text);
        require(!enc.find()||enc.group(1).equalsIgnoreCase("UTF-8"),"Unsupported XML encoding");
        return text;
    }
    private static Document parse(byte[] bytes) throws IOException {
        try {
            DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true); f.setValidating(false); f.setExpandEntityReferences(false);
            try { f.setXIncludeAware(false); } catch(UnsupportedOperationException ignored) { /* default is disabled */ }
            try { f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true); } catch(ParserConfigurationException ignored) { /* input already bounded */ }
            try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true); } catch(ParserConfigurationException ignored) { /* raw XML rejects DTD */ }
            try { f.setFeature("http://xml.org/sax/features/external-general-entities",false); } catch(ParserConfigurationException ignored) {}
            try { f.setFeature("http://xml.org/sax/features/external-parameter-entities",false); } catch(ParserConfigurationException ignored) {}
            DocumentBuilder b=f.newDocumentBuilder();
            b.setEntityResolver((publicId,systemId)->{ throw new SAXException("External entity rejected"); });
            return b.parse(new InputSource(new StringReader(xmlText(bytes))));
        } catch(ParserConfigurationException|SAXException|RuntimeException e) { throw new IOException("Unsafe or malformed XML",e); }
    }
    private static byte[] xml(Document doc) throws IOException {
        try {
            TransformerFactory f=TransformerFactory.newInstance();
            try { f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true); } catch(TransformerConfigurationException ignored) {}
            Transformer t=f.newTransformer();
            t.setOutputProperty(OutputKeys.ENCODING,"UTF-8");
            t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION,"no");
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            t.transform(new DOMSource(doc),new StreamResult(out));
            byte[] bytes=out.toByteArray(); require(bytes.length<=MAX_PART,"XML export size");
            return bytes;
        } catch(TransformerException e) { throw new IOException("XML serialization failed",e); }
    }

    private static List<Element> children(Element parent,String namespace,String local) {
        List<Element> result=new ArrayList<>();
        for(Node n=parent.getFirstChild();n!=null;n=n.getNextSibling()) {
            if(n instanceof Element && Objects.equals(namespace,n.getNamespaceURI())&&local.equals(n.getLocalName())) result.add((Element)n);
        }
        return result;
    }
    private static Element one(Element p,String local) throws IOException {
        List<Element> list=children(p,S,local);
        require(list.size()==1,"Missing or duplicate worksheet element: "+local);
        return list.get(0);
    }
    private static String text(Element el) { return el.getTextContent(); }
    private static List<Element> elements(Document doc,String namespace,String local) {
        NodeList nodes=doc.getElementsByTagNameNS(namespace,local);
        List<Element> out=new ArrayList<>();
        for(int i=0;i<nodes.getLength();i++)out.add((Element)nodes.item(i));
        return out;
    }
    private static String resolve(String relFile,String target) throws IOException {
        require(target!=null&&!target.isEmpty()&&!target.contains("\\")&&!target.contains(":")&&
            !target.contains("?")&&!target.contains("#")&&!target.contains("%"),"Unsupported relationship target");
        Deque<String> components=new ArrayDeque<>();
        if(!target.startsWith("/")&&!relFile.equals("_rels/.rels")) {
            int ix=relFile.lastIndexOf("/_rels/");
            require(ix>0,"Invalid relationship location");
            Collections.addAll(components,relFile.substring(0,ix).split("/"));
        }
        for(String part:target.replaceFirst("^/","").split("/",-1)) {
            if(part.equals("."))continue;
            if(part.equals("..")) { require(!components.isEmpty(),"Relationship traversal");components.removeLast(); }
            else {require(!part.isEmpty(),"Relationship target");components.addLast(part);}
        }
        return String.join("/",components);
    }
    private static String expectedContentType(String part) throws IOException {
        String base="application/vnd.openxmlformats-officedocument.";
        if(part.equals("xl/workbook.xml"))return base+"spreadsheetml.sheet.main+xml";
        if(part.equals("xl/styles.xml"))return base+"spreadsheetml.styles+xml";
        if(part.equals("xl/sharedStrings.xml"))return base+"spreadsheetml.sharedStrings+xml";
        if(part.matches("xl/worksheets/sheet[1-9][0-9]*\\.xml"))return base+"spreadsheetml.worksheet+xml";
        if(part.matches("xl/tables/table[1-9][0-9]*\\.xml"))return base+"spreadsheetml.table+xml";
        if(part.matches("xl/theme/theme[1-9][0-9]*\\.xml"))return base+"theme+xml";
        if(part.equals("xl/calcChain.xml"))return base+"spreadsheetml.calcChain+xml";
        if(part.equals("docProps/core.xml"))return "application/vnd.openxmlformats-package.core-properties+xml";
        if(part.equals("docProps/app.xml"))return base+"extended-properties+xml";
        if(part.equals("docProps/custom.xml"))return base+"custom-properties+xml";
        throw new IOException("Unsupported package part");
    }
    private static void expectedRoot(String part,Document doc) throws IOException {
        Element root=doc.getDocumentElement();
        String ns=S,local;
        if(part.equals("xl/workbook.xml"))local="workbook";
        else if(part.equals("xl/styles.xml"))local="styleSheet";
        else if(part.equals("xl/sharedStrings.xml"))local="sst";
        else if(part.startsWith("xl/worksheets/"))local="worksheet";
        else if(part.startsWith("xl/tables/"))local="table";
        else if(part.equals("xl/calcChain.xml"))local="calcChain";
        else if(part.startsWith("xl/theme/")){ns=THEME;local="theme";}
        else if(part.equals("docProps/core.xml")){ns=CORE;local="coreProperties";}
        else if(part.equals("docProps/app.xml")){ns=APP;local="Properties";}
        else if(part.equals("docProps/custom.xml")){ns=CUSTOM;local="Properties";}
        else throw new IOException("Unsupported XML root");
        require(ns.equals(root.getNamespaceURI())&&local.equals(root.getLocalName()),"Unexpected XML root");
    }
    private static List<Element> direct(Element root) {
        List<Element> out=new ArrayList<>();
        for(Node n=root.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element)out.add((Element)n);
        return out;
    }
    private static void validateManifest(Map<String,byte[]> parts) throws IOException {
        Document doc=parse(parts.get("[Content_Types].xml"));Element root=doc.getDocumentElement();
        require(CT.equals(root.getNamespaceURI())&&"Types".equals(root.getLocalName()),"Content types root");
        Map<String,String> overrides=new HashMap<>(),defaults=new HashMap<>();Set<String> folded=new HashSet<>();
        for(Element item:direct(root)){
            require(CT.equals(item.getNamespaceURI()),"Content type namespace");
            String type=item.getAttribute("ContentType");
            String lower=type.toLowerCase(Locale.ROOT);
            require(!type.isEmpty()&&!lower.contains("macroenabled")&&!lower.contains("vbaproject"),"Macro or missing content type");
            if(item.getLocalName().equals("Override")){
                String path=item.getAttribute("PartName");
                require(path.startsWith("/")&&safePath(path.substring(1))&&
                    folded.add(path.toLowerCase(Locale.ROOT))&&parts.containsKey(path.substring(1)),"Invalid content override");
                require(type.equals(expectedContentType(path.substring(1))),"Unexpected content override");
                overrides.put(path.substring(1),type);
            }else if(item.getLocalName().equals("Default")){
                String ext=item.getAttribute("Extension");
                require((ext.equals("xml")&&type.equals("application/xml")||
                    ext.equals("rels")&&type.equals("application/vnd.openxmlformats-package.relationships+xml"))&&
                    defaults.put(ext,type)==null,"Unsupported content default");
            }else throw new IOException("Unsupported content entry");
        }
        require(defaults.containsKey("rels"),"Missing relationships content type");
        for(String part:parts.keySet()){
            if(part.equals("[Content_Types].xml"))continue;
            if(part.toLowerCase(Locale.ROOT).endsWith(".rels")){
                require(part.endsWith(".rels"),"Ambiguous relationship extension");
                continue;
            }
            require(overrides.containsKey(part),"Unverified package content type");
            expectedRoot(part,parse(parts.get(part)));
        }
    }
    private static boolean allowedRelationship(String file,String type,String target) {
        if(file.equals("_rels/.rels"))
            return type.equals(R+"/officeDocument")&&target.equals("xl/workbook.xml")||
                type.equals("http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties")&&target.equals("docProps/core.xml")||
                type.equals(R+"/extended-properties")&&target.equals("docProps/app.xml")||
                type.equals(R+"/custom-properties")&&target.equals("docProps/custom.xml");
        if(file.equals("xl/_rels/workbook.xml.rels"))
            return type.equals(R+"/worksheet")&&target.matches("xl/worksheets/sheet[1-9][0-9]*\\.xml")||
                type.equals(R+"/styles")&&target.equals("xl/styles.xml")||
                type.equals(R+"/sharedStrings")&&target.equals("xl/sharedStrings.xml")||
                type.equals(R+"/theme")&&target.matches("xl/theme/theme[1-9][0-9]*\\.xml")||
                type.equals(R+"/calcChain")&&target.equals("xl/calcChain.xml");
        return file.matches("xl/worksheets/_rels/sheet[1-9][0-9]*\\.xml\\.rels")&&
            type.equals(R+"/table")&&target.matches("xl/tables/table[1-9][0-9]*\\.xml");
    }
    private static Map<String,String> workbookPaths(Map<String,byte[]> parts) throws IOException {
        validateManifest(parts);
        Map<String,String> workbookRels=new HashMap<>();Set<String> targets=new HashSet<>();int rootWorkbook=0;
        for(Map.Entry<String,byte[]> entry:parts.entrySet()) {
            String file=entry.getKey();
            if(!file.toLowerCase(Locale.ROOT).endsWith(".rels"))continue;
            require(file.endsWith(".rels"),"Ambiguous relationship extension");
            if(!file.equals("_rels/.rels")&&!file.equals("xl/_rels/workbook.xml.rels")){
                require(file.matches("xl/worksheets/_rels/sheet[1-9][0-9]*\\.xml\\.rels"),"Unsupported relationship part");
                String owner=file.replace("/_rels/","/"); owner=owner.substring(0,owner.length()-5);
                require(parts.containsKey(owner),"Orphan relationship part");
            }
            Document doc=parse(entry.getValue());Element root=doc.getDocumentElement();
            require(P.equals(root.getNamespaceURI())&&"Relationships".equals(root.getLocalName()),"Relationship namespace");
            Set<String> ids=new HashSet<>();Set<String> kinds=new HashSet<>();
            for(Element rel:direct(root)) {
                require(P.equals(rel.getNamespaceURI())&&"Relationship".equals(rel.getLocalName()),"Unknown relationship element");
                String id=rel.getAttribute("Id"),type=rel.getAttribute("Type");
                require(id.matches("[A-Za-z_][A-Za-z0-9_.-]{0,127}")&&ids.add(id.toLowerCase(Locale.ROOT)),"Invalid relationship");
                require(!rel.hasAttribute("TargetMode")||rel.getAttribute("TargetMode").equals("Internal"),"External relationship");
                String target=resolve(file,rel.getAttribute("Target"));
                require(parts.containsKey(target)&&allowedRelationship(file,type,target)&&targets.add(target),"Unverified relationship");
                require(type.equals(R+"/worksheet")||type.equals(R+"/table")||kinds.add(type),"Duplicate relationship type");
                if(file.equals("_rels/.rels")&&type.equals(R+"/officeDocument"))rootWorkbook++;
                if(file.equals("xl/_rels/workbook.xml.rels")&&type.equals(R+"/worksheet"))workbookRels.put(id,target);
            }
        }
        require(rootWorkbook==1,"Exactly one verified root workbook relationship");
        for(String part:parts.keySet())if(!part.equals("[Content_Types].xml")&&!part.endsWith(".rels"))
            require(targets.contains(part),"Orphan package part");
        Document workbook=parse(parts.get("xl/workbook.xml"));
        Map<String,String> paths=new LinkedHashMap<>(); Set<String> destinations=new HashSet<>(),names=new HashSet<>();
        Element sheets=one(workbook.getDocumentElement(),"sheets");
        for(Element sheet:direct(sheets)) {
            require(S.equals(sheet.getNamespaceURI())&&"sheet".equals(sheet.getLocalName()),"Unknown sheet element");
            String name=sheet.getAttribute("name"),target=workbookRels.get(sheet.getAttributeNS(R,"id"));
            require(!name.isEmpty()&&name.length()<=31&&name.matches("[^\\[\\]:*?/\\\\]+")&&target!=null&&
                destinations.add(target)&&names.add(name.toLowerCase(Locale.ROOT)),"Unsupported or duplicate sheet mapping");
            paths.put(name,target);
        }
        require(destinations.size()==workbookRels.size()&&paths.keySet().containsAll(HEADERS.keySet()),"Required owned worksheet missing");
        return paths;
    }
    private static List<String> stringTable(Map<String,byte[]> parts) throws IOException {
        byte[] raw=parts.get("xl/sharedStrings.xml");
        if(raw==null)return Collections.emptyList();
        Document doc=parse(raw); List<String> strings=new ArrayList<>();
        require(S.equals(doc.getDocumentElement().getNamespaceURI()),"Shared strings namespace");
        long total=0;
        for(Element si:elements(doc,S,"si")) {
            String value=richText(si);
            total+=value.length();
            require(strings.size()<100_000&&total<=MAX_EXPANDED,"Shared string limit");
            strings.add(value);
        }
        return strings;
    }
    private static String richText(Element parent) throws IOException {
        StringBuilder s=new StringBuilder();
        for(Node n=parent.getFirstChild();n!=null;n=n.getNextSibling()) {
            if(!(n instanceof Element))continue;
            Element e=(Element)n;
            require(S.equals(e.getNamespaceURI()),"Rich text namespace");
            if(e.getLocalName().equals("t"))s.append(text(e));
            else if(e.getLocalName().equals("r")) {
                List<Element> ts=children(e,S,"t");require(ts.size()==1,"Unsupported rich text");s.append(text(ts.get(0)));
            } else throw new IOException("Unsupported rich text variant");
        }
        return s.toString();
    }
    private static int col(String letters) {
        int number=0;
        for(char c:letters.toCharArray())number=number*26+c-'A'+1;
        return number-1;
    }
    private static String colName(int pos) {
        StringBuilder s=new StringBuilder();
        for(int n=pos+1;n>0;n=(n-1)/26)s.insert(0,(char)('A'+(n-1)%26));
        return s.toString();
    }
    private static void requireNumber(String raw,String header) throws IOException {
        require(raw.matches("[0-9]{1,19}(\\.[0-9]{1,6})?"),"Invalid raw numeric");
        if(header.equals("revision")||header.equals("traveler_count"))
            require(raw.matches("[0-9]{1,19}"),"Integer column required");
        // Excel's decimal interchange is limited to 15 significant digits. Refuse values which
        // would silently lose precision when opened/saved by a spreadsheet application.
        require(new java.math.BigDecimal(raw).stripTrailingZeros().precision()<=15&&
            new java.math.BigDecimal(raw).precision()-new java.math.BigDecimal(raw).scale()<=15,
            "Numeric precision exceeds XLSX");
    }
    private static String value(Element cell,List<String> shared,String header,boolean headerRow) throws IOException {
        for(Element e:direct(cell))require(S.equals(e.getNamespaceURI())&&
            (e.getLocalName().equals("v")||e.getLocalName().equals("is")),"Formula or unsupported owned cell");
        String type=cell.getAttribute("t");
        List<Element> values=children(cell,S,"v"),inline=children(cell,S,"is");
        require(values.size()<=1&&inline.size()<=1,"Duplicate cell value");
        boolean num=!headerRow&&numeric(header),flag=!headerRow&&bool(header);
        boolean blank=values.isEmpty()&&inline.isEmpty();
        if(blank){
            require(type.isEmpty()||type.equals("n")||type.equals("inlineStr"),"Invalid empty cell type");
            return "";
        }
        if(type.equals("inlineStr")){
            require(values.isEmpty()&&inline.size()==1,"Mixed inline cell");
            String v=richText(inline.get(0));
            if(v.isEmpty())return "";
            require(!num&&!flag,"Expected raw numeric/boolean, got text");
            return v;
        }
        require(inline.isEmpty()&&values.size()==1,"Unexpected cell representation");
        String raw=text(values.get(0));
        if(type.equals("s")){
            require(raw.matches("[0-9]{1,6}"),"Invalid shared string index");
            int ix=Integer.parseInt(raw);require(ix<shared.size(),"Invalid shared string index");
            String v=shared.get(ix);
            if(v.isEmpty())return "";
            require(!num&&!flag,"Expected raw numeric/boolean, got shared text");
            return v;
        }
        if(type.equals("b")){
            require(flag&&(raw.equals("0")||raw.equals("1")),"Invalid raw boolean type");
            return raw.equals("1")?"true":"false";
        }
        require(type.isEmpty()||type.equals("n"),"Unsupported cell type");
        if(raw.isEmpty())return "";
        require(num&&!flag,"Invalid raw numeric or expected literal string");
        requireNumber(raw,header);
        return raw;
    }

    private static int endQuoted(String formula,int i,char quote,StringBuilder decoded) throws IOException {
        for(int n=i+1;n<formula.length();n++){
            char c=formula.charAt(n);
            if(c==quote){
                if(n+1<formula.length()&&formula.charAt(n+1)==quote){decoded.append(c);n++;continue;}
                return n+1;
            }
            decoded.append(c);
        }
        throw new IOException("Unterminated formula literal");
    }
    private static int skipSpace(String s,int n){while(n<s.length()&&Character.isWhitespace(s.charAt(n)))n++;return n;}
    private static boolean localSheet(Set<String> names,String name){
        return names.contains(name.toLowerCase(Locale.ROOT));
    }
    private static String normalizeFunction(String name) {
        String upper=name.toUpperCase(Locale.ROOT);
        if(upper.startsWith("_XLFN."))upper=upper.substring(6);
        if(upper.startsWith("_XLWS."))upper=upper.substring(6);
        return upper;
    }
    /** Conservative local formula grammar. Unknown names, calls, structured/external refs and DDE fail closed. */
    private static void safeFormula(String f,Set<String> names) throws IOException {
        require(f!=null&&!f.trim().isEmpty()&&f.length()<=8192,"Unsupported formula");
        for(int i=0;i<f.length();){
            char c=f.charAt(i);
            if(Character.isWhitespace(c)){i++;continue;}
            if(c=='"'){i=endQuoted(f,i,'"',new StringBuilder());continue;}
            if(c=='\''){
                StringBuilder name=new StringBuilder();int n=endQuoted(f,i,'\'',name);n=skipSpace(f,n);
                require(n<f.length()&&f.charAt(n)=='!'&&localSheet(names,name.toString()),"Unknown sheet reference");
                i=n+1;continue;
            }
            Matcher ident=IDENT.matcher(f);ident.region(i,f.length());
            if(ident.lookingAt()){
                String token=ident.group();int end=ident.end(),next=skipSpace(f,end);
                if(next<f.length()&&f.charAt(next)=='!'){
                    require(localSheet(names,token),"Unknown sheet reference");i=next+1;continue;
                }
                if(next<f.length()&&f.charAt(next)=='('){
                    require(SAFE_FUNCTIONS.contains(normalizeFunction(token)),"Unapproved formula function");i=next;continue;
                }
                if(token.equalsIgnoreCase("TRUE")||token.equalsIgnoreCase("FALSE")){i=end;continue;}
            }
            Matcher ref=REF.matcher(f);ref.region(i,f.length());
            if(ref.lookingAt()){
                int n=ref.end();
                require(n==f.length()||!Character.isLetterOrDigit(f.charAt(n))&&f.charAt(n)!='_'&&f.charAt(n)!='.',"Ambiguous cell reference");
                String address=ref.group().replace("$","").toUpperCase(Locale.ROOT);
                int split=0;while(split<address.length()&&address.charAt(split)>='A'&&address.charAt(split)<='Z')split++;
                require(split>0&&col(address.substring(0,split))<16384&&
                    Integer.parseInt(address.substring(split))<=1048576,"Out-of-grid formula reference");
                i=n;continue;
            }
            Matcher number=NUMBER.matcher(f);number.region(i,f.length());
            if(number.lookingAt()){i=number.end();continue;}
            require("=+-*/^%&<>(){},;:".indexOf(c)>=0,"Unsupported formula token");
            i++;
        }
    }
    private static boolean scanFormulas(Document doc,Set<String> sheets) throws IOException {
        NodeList all=doc.getElementsByTagName("*");boolean found=false;
        Set<String> formulaNames=new HashSet<>(Arrays.asList("f","formula","formula1","formula2","definedname",
            "calculatedcolumnformula","totalsrowformula"));
        for(int i=0;i<all.getLength();i++){
            Element e=(Element)all.item(i);String local=e.getLocalName();
            if(local==null||!formulaNames.contains(local.toLowerCase(Locale.ROOT)))continue;
            require(S.equals(e.getNamespaceURI()),"Unsupported formula namespace");
            require(!local.equalsIgnoreCase("calculatedColumnFormula")&&!local.equalsIgnoreCase("totalsRowFormula"),
                "Calculated table formula unsupported");
            require(!e.hasAttribute("t")||e.getAttribute("t").equals("normal"),"Unsupported formula form");
            safeFormula(text(e),sheets);found=true;
        }
        return found;
    }
    private static Table readTable(Document doc,String name,List<String> shared) throws IOException {
        require(S.equals(doc.getDocumentElement().getNamespaceURI()),"Worksheet namespace");
        Element sheetData=one(doc.getDocumentElement(),"sheetData");
        List<String> widest=name.equals("Stays")?LODGING_HEADERS:HEADERS.get(name);
        int width=widest.size(); List<List<String>> rows=new ArrayList<>();
        int previous=0; boolean gap=false; long total=0;
        for(Element row:direct(sheetData)) {
            require(S.equals(row.getNamespaceURI())&&"row".equals(row.getLocalName()),"Unsupported sheetData element");
            String rn=row.getAttribute("r");require(rn.matches("[1-9][0-9]{0,5}"),"Invalid row index");
            int index=Integer.parseInt(rn);
            require(index>previous&&index<=MAX_ROWS+2,"Unordered or oversized owned row");
            if(index!=previous+1)gap=true;
            previous=index;
            List<String> cells=new ArrayList<>(Collections.nCopies(width,""));
            Set<Integer> cols=new HashSet<>();
            boolean nonempty=false;
            for(Element cell:direct(row)) {
                require(S.equals(cell.getNamespaceURI())&&"c".equals(cell.getLocalName()),"Unsupported row element");
                Matcher m=CELL.matcher(cell.getAttribute("r"));require(m.matches(),"Invalid cell coordinate");
                int c=col(m.group(1));
                require(Integer.parseInt(m.group(2))==index&&cols.add(c),"Cell coordinate mismatch");
                String v=value(cell,shared,c<width?widest.get(c):"",index==1);
                require(c<width||v.isEmpty(),"Extra owned column");
                if(c<width){cells.set(c,v);total+=v.length();nonempty|=!v.isEmpty();}
            }
            require(total<=MAX_CHARS,"Owned sheet text limit");
            if(nonempty){
                require(!gap&&index==rows.size()+1,"Gap in owned table");
                rows.add(cells);
            } else if(index<=rows.size()+1)gap=true;
        }
        require(!rows.isEmpty(),"Exact owned headers required");
        if(name.equals("Stays")&&!rows.get(0).equals(LODGING_HEADERS)){
            int legacyWidth=HEADERS.get(name).size();
            List<List<String>> legacyRows=new ArrayList<>();
            for(List<String> row:rows){
                require(row.subList(legacyWidth,width).stream().allMatch(String::isEmpty),"Extra owned column");
                legacyRows.add(new ArrayList<>(row.subList(0,legacyWidth)));
            }
            rows=legacyRows;
        }
        require(validHeaders(name,rows.get(0)),"Exact owned headers required");
        List<List<String>> data=rows.subList(1,rows.size());
        require(!name.equals("Trip")||data.size()==1,"Exactly one Trip row required");
        return new Table(rows.get(0),data);
    }
    static Parsed read(byte[] bytes) throws IOException {
        Map<String,byte[]> parts=unzip(bytes);
        Map<String,String> paths=workbookPaths(parts);
        List<String> shared=stringTable(parts);
        Map<String,Table> tables=new LinkedHashMap<>();
        Set<String> names=new HashSet<>();for(String name:paths.keySet())names.add(name.toLowerCase(Locale.ROOT));
        boolean dependency=false,manual=false;
        for(Map.Entry<String,byte[]> entry:parts.entrySet()){
            if(entry.getKey().equals("[Content_Types].xml")||entry.getKey().endsWith(".rels"))continue;
            Document part=parse(entry.getValue());
            dependency|=scanFormulas(part,names);
            if(entry.getKey().equals("xl/workbook.xml"))for(Element calc:elements(part,S,"calcPr"))
                manual|="manual".equals(calc.getAttribute("calcMode"));
        }
        for(Map.Entry<String,String> path:paths.entrySet()){
            Document sheet=parse(parts.get(path.getValue()));
            if(HEADERS.containsKey(path.getKey())) tables.put(path.getKey(),readTable(sheet,path.getKey(),shared));
        }
        validateTables(tables);
        return new Parsed(sha256(bytes),tables,parts,paths,dependency,manual);
    }
    private static void validateTables(Map<String,Table> tables) throws IOException {
        require(tables.keySet().equals(HEADERS.keySet()),"Exact owned tables required");
        int count=0; long chars=0,bytes=0;
        for(Map.Entry<String,List<String>> entry:HEADERS.entrySet()){
            Table t=tables.get(entry.getKey());
            require(t!=null&&validHeaders(entry.getKey(),t.header),"Header mismatch");
            require(!entry.getKey().equals("Trip")||t.rows.size()==1,"Exactly one Trip row");
            if(!entry.getKey().equals("Trip"))count+=t.rows.size();
            Set<String> ids=new HashSet<>();
            int uidColumn=entry.getKey().equals("Trip")?0:2;
            for(List<String> row:t.rows){
                require(row.size()==t.header.size(),"Row width");
                require(row.get(uidColumn).matches("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}")&&ids.add(row.get(uidColumn)),"Invalid or duplicate row UID");
                for(String value:row){
                    require(value!=null,"Null literal");
                    chars+=value.length();bytes+=value.getBytes(StandardCharsets.UTF_8).length;
                    require(value.length()<=8192,"Cell length");
                }
            }
        }
        require(count<=MAX_ROWS&&chars<=MAX_CHARS&&bytes<=MAX_CHARS,"Aggregate workbook bounds");
    }
    private static boolean numeric(String header) {
        return Arrays.asList("traveler_count","budget_amount","revision","quantity","unit_price","exchange_rate_ils","actual_amount").contains(header);
    }
    private static boolean bool(String header) {
        return Arrays.asList("include_default","locked","deleted").contains(header);
    }
    private static void appendLiteral(Document d,Element cell,String name,String value,boolean header) throws IOException {
        if(value.isEmpty())return;
        if(!header&&numeric(name)){
            requireNumber(value,name);
            cell.setAttribute("t","n");Element v=d.createElementNS(S,"v");v.setTextContent(value);cell.appendChild(v);
        } else if(!header&&bool(name)){
            require(value.equals("true")||value.equals("false"),"Unsupported boolean export");
            cell.setAttribute("t","b");Element v=d.createElementNS(S,"v");v.setTextContent(value.equals("true")?"1":"0");cell.appendChild(v);
        } else {
            cell.setAttribute("t","inlineStr");
            Element is=d.createElementNS(S,"is"),t=d.createElementNS(S,"t");
            t.setAttributeNS(XMLConstants.XML_NS_URI,"xml:space","preserve");t.setTextContent(value);
            is.appendChild(t);cell.appendChild(is);
        }
    }

    private static byte[] writeTable(byte[] original,Table old,Table next) throws IOException {
        Document d=parse(original);Element root=d.getDocumentElement(),data=one(root,"sheetData");
        boolean resize=old.rows.size()!=next.rows.size();
        // Table/merge/filter/range metadata can refer to old cells. Preserve existing XML exactly
        // for unrelated sheets; reject unsupported structural edits instead of corrupting ranges.
        if(resize)for(String feature:Arrays.asList("tableParts","mergeCells","conditionalFormatting",
                "dataValidations","drawing","legacyDrawing","hyperlinks","extLst"))
            require(elements(d,S,feature).isEmpty(),"Owned worksheet resize unsupported: "+feature);
        List<Element> originalRows=children(data,S,"row");
        Map<Integer,Element> byRow=new HashMap<>();
        for(Element row:originalRows)byRow.put(Integer.parseInt(row.getAttribute("r")),row);
        List<List<String>> all=new ArrayList<>();all.add(next.header);all.addAll(next.rows);
        int oldCount=old.rows.size()+1;
        for(int i=0;i<Math.max(oldCount,all.size());i++){
            int n=i+1;
            Element row=byRow.get(n);
            Element template=row;
            if(template==null&&n>1)template=byRow.get(Math.max(2,oldCount));
            if(row==null){
                row=template==null?d.createElementNS(S,"row"):(Element)template.cloneNode(false);
                row.setAttribute("r",Integer.toString(n));
                // Add at correct numeric position, before any existing trailing styled rows.
                Node before=null;
                for(Element existing:children(data,S,"row"))if(Integer.parseInt(existing.getAttribute("r"))>n){before=existing;break;}
                data.insertBefore(row,before);
            }
            Map<Integer,Element> styleCells=new HashMap<>(),existingCells=new HashMap<>();
            if(template!=null)for(Element c:children(template,S,"c")){
                Matcher m=CELL.matcher(c.getAttribute("r"));if(m.matches())styleCells.put(col(m.group(1)),c);
            }
            for(Element c:children(row,S,"c")){
                Matcher m=CELL.matcher(c.getAttribute("r"));if(m.matches())existingCells.put(col(m.group(1)),c);
            }
            for(int c=0;c<next.header.size();c++){
                String nextValue=i<all.size()?all.get(i).get(c):"";
                String oldValue=i==0?old.header.get(c):i<=old.rows.size()?old.rows.get(i-1).get(c):"";
                if(oldValue.equals(nextValue))continue;
                Element cell=existingCells.get(c);
                if(cell==null){
                    cell=d.createElementNS(S,"c");
                    cell.setAttribute("r",colName(c)+n);
                    Element style=styleCells.get(c);
                    if(style!=null&&style.hasAttribute("s"))cell.setAttribute("s",style.getAttribute("s"));
                    Node before=null;
                    for(Element existing:children(row,S,"c")){
                        Matcher m=CELL.matcher(existing.getAttribute("r"));
                        if(m.matches()&&col(m.group(1))>c){before=existing;break;}
                    }
                    row.insertBefore(cell,before);
                }
                require(!cell.hasAttribute("cm")&&!cell.hasAttribute("vm"),"Unsupported cell metadata");
                for(Node child=cell.getFirstChild();child!=null;child=child.getNextSibling()){
                    if(child instanceof Element)require(S.equals(child.getNamespaceURI())&&
                        (child.getLocalName().equals("v")||child.getLocalName().equals("is")),"Unsupported cell extension");
                }
                while(cell.getFirstChild()!=null)cell.removeChild(cell.getFirstChild());
                cell.removeAttribute("t");
                appendLiteral(d,cell,next.header.get(c),nextValue,i==0);
            }
        }
        // Preserve dimension/style extent when shrinking; extend dimensions only when appending.
        if(next.rows.size()>old.rows.size()){
            for(Element e:children(root,S,"dimension")){
                String ref=e.getAttribute("ref");
                String[] split=ref.split(":",-1);
                Matcher last=CELL.matcher(split[split.length-1]);
                require(split.length<=2&&last.matches(),"Unsupported worksheet dimension");
                int endCol=Math.max(col(last.group(1)),next.header.size()-1);
                int endRow=Math.max(Integer.parseInt(last.group(2)),all.size());
                e.setAttribute("ref",split[0]+":"+colName(endCol)+endRow);
            }
        }
        if(resize)for(Element e:children(root,S,"autoFilter")){
            for(Node child=e.getFirstChild();child!=null;child=child.getNextSibling())
                require(!(child instanceof Element),"Filtered worksheet resize unsupported");
            e.setAttribute("ref","A1:"+colName(next.header.size()-1)+all.size());
        }
        return xml(d);
    }
    /** New explicit export only. No source template, file IO or modification of an existing workbook. */
    static byte[] createFresh(Map<String,Table> replacement) throws IOException {
        validateTables(replacement);
        String base="application/vnd.openxmlformats-officedocument.";
        StringBuilder types=new StringBuilder("<Types xmlns=\""+CT+"\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\""+base+"spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\""+base+"spreadsheetml.styles+xml\"/>");
        StringBuilder book=new StringBuilder("<workbook xmlns=\""+S+"\" xmlns:r=\""+R+"\"><bookViews><workbookView activeTab=\"0\"/></bookViews><sheets>");
        StringBuilder rels=new StringBuilder("<Relationships xmlns=\""+P+"\">");
        Map<String,byte[]> parts=new LinkedHashMap<>();
        int n=0;
        for(String name:HEADERS.keySet()){
            int id=++n; String path="worksheets/sheet"+id+".xml";
            book.append("<sheet name=\"").append(name).append("\" sheetId=\"").append(id).append("\" r:id=\"rId").append(id).append("\"/>");
            rels.append("<Relationship Id=\"rId").append(id).append("\" Type=\"").append(R).append("/worksheet\" Target=\"").append(path).append("\"/>");
            types.append("<Override PartName=\"/xl/").append(path).append("\" ContentType=\"").append(base).append("spreadsheetml.worksheet+xml\"/>");
            parts.put("xl/"+path,freshSheet(name,replacement.get(name)));
        }
        rels.append("<Relationship Id=\"rIdStyles\" Type=\"").append(R).append("/styles\" Target=\"styles.xml\"/></Relationships>");
        parts.put("xl/workbook.xml",utf8(book.append("</sheets></workbook>").toString()));
        parts.put("xl/_rels/workbook.xml.rels",utf8(rels.toString()));
        parts.put("_rels/.rels",utf8("<Relationships xmlns=\""+P+"\"><Relationship Id=\"rId1\" Type=\""+R+"/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>"));
        parts.put("[Content_Types].xml",utf8(types.append("</Types>").toString()));
        parts.put("xl/styles.xml",utf8(freshStyles()));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream out=new ZipOutputStream(bytes)){
            for(Map.Entry<String,byte[]> e:parts.entrySet()){
                out.putNextEntry(new ZipEntry(e.getKey()));out.write(e.getValue());out.closeEntry();
            }
        }
        byte[] result=bytes.toByteArray();require(result.length<=MAX_INPUT,"Export size limit");
        Parsed checked=read(result);
        for(String name:HEADERS.keySet())require(checked.tables.get(name).header.equals(replacement.get(name).header)&&
                checked.tables.get(name).rows.equals(replacement.get(name).rows),"Fresh export roundtrip mismatch");
        return result;
    }
    private static byte[] utf8(String value){return value.getBytes(StandardCharsets.UTF_8);}
    // Exact canonical light category palette from DriveTripSyncSchema.lightColor.
    private static final String[] FRESH_CATEGORIES={"STAY","TRANSIT","SIGHTSEEING","FOOD","SOCIAL","OTHER"};
    private static final String[] FRESH_COLORS={"6154A9","1E63A3","086E66","984E12","98446E","4B6669"};
    private static int freshCategoryStyle(String category,String hex)throws IOException{
        for(int i=0;i<FRESH_CATEGORIES.length;i++)if(FRESH_CATEGORIES[i].equals(category)){
            require(("#"+FRESH_COLORS[i]).equals(hex),"Category color mismatch");
            return 2+i;
        }
        throw new IOException("Unknown category");
    }
    private static String freshStyles(){
        StringBuilder s=new StringBuilder("<styleSheet xmlns=\""+S+"\"><fonts count=\"3\">"+
          "<font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><color rgb=\"FFFFFFFF\"/><name val=\"Calibri\"/></font>"+
          "<font><b/><sz val=\"11\"/><color rgb=\"FFFFFFFF\"/><name val=\"Calibri\"/></font></fonts>"+
          "<fills count=\"9\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill>"+
          "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF23304D\"/><bgColor indexed=\"64\"/></patternFill></fill>");
        for(String color:FRESH_COLORS)s.append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF").append(color).append("\"/><bgColor indexed=\"64\"/></patternFill></fill>");
        s.append("</fills><borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>"+
           "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"+
           "<cellXfs count=\"8\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>"+
           "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" borderId=\"0\" xfId=\"0\" applyFill=\"1\" applyFont=\"1\"/>");
        for(int i=0;i<FRESH_COLORS.length;i++)s.append("<xf numFmtId=\"0\" fontId=\"2\" fillId=\"").append(3+i).append("\" borderId=\"0\" xfId=\"0\" applyFill=\"1\" applyFont=\"1\"/>");
        return s.append("</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>").toString();
    }
    private static byte[] freshSheet(String name,Table table)throws IOException{
        int width=table.header.size(),count=table.rows.size()+1;
        Document doc=parse(utf8("<worksheet xmlns=\""+S+"\"><dimension ref=\"A1:"+colName(width-1)+count+"\"/><sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews><cols/><sheetData/></worksheet>"));
        Element root=doc.getDocumentElement(),columns=one(root,"cols"),data=one(root,"sheetData");
        int category=table.header.indexOf("category"),color=table.header.indexOf("color_hex");
        for(int c=0;c<width;c++){
            String key=table.header.get(c);Element col=doc.createElementNS(S,"col");
            col.setAttribute("min",Integer.toString(c+1));col.setAttribute("max",Integer.toString(c+1));
            col.setAttribute("width",key.equals("title")||key.equals("notes")||key.equals("location")||key.equals("lodging_address")?"34":key.endsWith("_uid")?"24":"18");
            col.setAttribute("customWidth","1");columns.appendChild(col);
        }
        for(int i=0;i<count;i++){
            List<String> values=i==0?table.header:table.rows.get(i-1);
            int accent=i>0&&name.equals("Vuelty Sync")?freshCategoryStyle(values.get(category),values.get(color)):0;
            Element row=doc.createElementNS(S,"row");row.setAttribute("r",Integer.toString(i+1));data.appendChild(row);
            for(int c=0;c<width;c++){
                Element cell=doc.createElementNS(S,"c");cell.setAttribute("r",colName(c)+(i+1));
                if(i==0)cell.setAttribute("s","1");
                else if(accent!=0&&(c==category||c==color))cell.setAttribute("s",Integer.toString(accent));
                appendLiteral(doc,cell,table.header.get(c),values.get(c),i==0);row.appendChild(cell);
            }
        }
        return xml(doc);
    }
    static byte[] rewrite(byte[] source,String expectedSourceSha,Map<String,Table> replacement) throws IOException {
        require(source!=null&&expectedSourceSha!=null&&expectedSourceSha.equals(sha256(source)),"Source changed");
        validateTables(replacement);
        Parsed original=read(source);
        Map<String,byte[]> next=new LinkedHashMap<>(original.parts);boolean changed=false;
        for(String name:HEADERS.keySet()){
            String path=original.sheetPaths.get(name);
            Table old=original.tables.get(name),table=replacement.get(name);
            // Shape migration is a separate explicit operation, never part of a replacement export.
            require(old.header.equals(table.header),"Owned header migration is not authorized");
            if(old.rows.equals(table.rows))continue;
            changed=true;
            require(!original.dependentFormulaOrName||!original.manualCalculation,
                "Manual calculation workbook cannot safely refresh formula caches");
            require(old.rows.size()==table.rows.size()||!original.dependentFormulaOrName,
                "Resize blocked: workbook formulas or defined names may depend on range");
            int uid=name.equals("Trip")?0:2;
            for(int i=0;i<Math.min(old.rows.size(),table.rows.size());i++)
                require(old.rows.get(i).get(uid).equals(table.rows.get(i).get(uid)),"Stable row UID/order required");
            next.put(path,writeTable(original.parts.get(path),old,table));
        }
        if(!changed)return source.clone();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream out=new ZipOutputStream(bytes)){
            for(Map.Entry<String,byte[]> e:next.entrySet()){
                out.putNextEntry(new ZipEntry(e.getKey()));out.write(e.getValue());out.closeEntry();
            }
        }
        byte[] exported=bytes.toByteArray();
        require(exported.length<=MAX_INPUT,"Export size limit");
        Parsed checked=read(exported);
        for(String name:HEADERS.keySet())require(checked.tables.get(name).header.equals(replacement.get(name).header)&&
            checked.tables.get(name).rows.equals(replacement.get(name).rows),"Roundtrip mismatch");
        Set<String> owned=new HashSet<>();for(String name:HEADERS.keySet())owned.add(original.sheetPaths.get(name));
        for(Map.Entry<String,byte[]> e:original.parts.entrySet())if(!owned.contains(e.getKey()))
            require(Arrays.equals(e.getValue(),checked.parts.get(e.getKey())),"Unrelated part changed");
        return exported;
    }
}
