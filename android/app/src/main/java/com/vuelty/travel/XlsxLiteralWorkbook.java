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
    private static final Pattern EXTERNAL_FORMULA = Pattern.compile(
        "(?i)(?:\\b(?:WEBSERVICE|RTD|HYPERLINK|IMAGE|IMPORTXML|IMPORTDATA|IMPORTRANGE|FILTERXML|DDE)\\s*\\(|\\[[0-9]+\\]|\\[[^]\\r\\n]+\\.(?:xlsx?|xlsm|csv)\\])");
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
        private final boolean dependentFormulaOrName;
        private Parsed(String sha,Map<String,Table> tables,Map<String,byte[]> parts,Map<String,String> paths,
                       boolean dependentFormulaOrName) {
            this.sourceSha256=sha; this.tables=Collections.unmodifiableMap(tables); this.parts=parts;
            this.sheetPaths=paths; this.dependentFormulaOrName=dependentFormulaOrName;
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
        if(name==null||name.isEmpty()||name.startsWith("/")||name.contains("\\")||name.contains(":")||name.contains("\u0000")) return false;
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
    private static Map<String,String> workbookPaths(Map<String,byte[]> parts) throws IOException {
        // Reject any external relationship, even on unrelated sheets. Never fetch targets.
        Map<String,String> workbookRels=new HashMap<>();
        for(Map.Entry<String,byte[]> entry:parts.entrySet()) {
            if(!entry.getKey().endsWith(".rels"))continue;
            Document doc=parse(entry.getValue());
            require(P.equals(doc.getDocumentElement().getNamespaceURI()),"Relationship namespace");
            Set<String> ids=new HashSet<>();
            for(Element rel:elements(doc,P,"Relationship")) {
                String id=rel.getAttribute("Id"),type=rel.getAttribute("Type");
                require(!id.isEmpty()&&ids.add(id)&&!type.isEmpty(),"Invalid relationship");
                require(!rel.hasAttribute("TargetMode")||rel.getAttribute("TargetMode").equals("Internal"),"External relationship");
                String target=resolve(entry.getKey(),rel.getAttribute("Target"));
                require(parts.containsKey(target),"Missing relationship target");
                if(entry.getKey().equals("xl/_rels/workbook.xml.rels")&&type.equals(R+"/worksheet")) {
                    require(target.startsWith("xl/worksheets/")&&target.endsWith(".xml"),"Unsupported worksheet target");
                    workbookRels.put(id,target);
                }
            }
        }
        Document types=parse(parts.get("[Content_Types].xml"));
        require(!types.getDocumentElement().getTextContent().toLowerCase(Locale.ROOT).contains("macroenabled"),"Macro workbook");
        for(Element e:elements(types,"http://schemas.openxmlformats.org/package/2006/content-types","Override")){
            String type=e.getAttribute("ContentType").toLowerCase(Locale.ROOT);
            require(!type.contains("macroenabled")&&!type.contains("vbaproject"),"Macro content type");
        }
        Document workbook=parse(parts.get("xl/workbook.xml"));
        require(S.equals(workbook.getDocumentElement().getNamespaceURI()),"Unsupported workbook XML");
        for(Element name:elements(workbook,S,"definedName")) require(!EXTERNAL_FORMULA.matcher(text(name)).find(),"External defined name");
        Map<String,String> paths=new LinkedHashMap<>(); Set<String> destinations=new HashSet<>();
        for(Element sheet:elements(workbook,S,"sheet")) {
            String name=sheet.getAttribute("name"),target=workbookRels.get(sheet.getAttributeNS(R,"id"));
            require(!name.isEmpty()&&target!=null&&destinations.add(target)&&!paths.containsKey(name),"Unsupported sheet mapping");
            paths.put(name,target);
        }
        require(paths.keySet().containsAll(HEADERS.keySet()),"Required owned worksheet missing");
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
    private static String value(Element cell,List<String> shared) throws IOException {
        require(children(cell,S,"f").isEmpty(),"Formula in owned worksheet");
        String type=cell.getAttribute("t");
        List<Element> values=children(cell,S,"v");
        require(values.size()<=1,"Duplicate cell value");
        if(type.equals("inlineStr")){
            require(values.isEmpty(),"Mixed inline cell");
            List<Element> in=children(cell,S,"is");
            require(in.size()<=1,"Duplicate inline value");
            return in.isEmpty()?"":richText(in.get(0));
        }
        require(children(cell,S,"is").isEmpty(),"Unexpected inline cell");
        if(values.isEmpty())return "";
        String raw=text(values.get(0));
        if(type.equals("s")) {
            require(raw.matches("[0-9]{1,6}"),"Invalid shared string index");
            int ix=Integer.parseInt(raw);require(ix<shared.size(),"Invalid shared string index");return shared.get(ix);
        }
        if(type.equals("b")) { require(raw.equals("0")||raw.equals("1"),"Invalid boolean cell");return raw.equals("1")?"true":"false"; }
        require(type.isEmpty()||type.equals("n")||type.equals("str"),"Unsupported cell type");
        return raw;
    }
    private static void checkExternalFormulas(Document doc) throws IOException {
        for(Element f:elements(doc,S,"f"))require(!EXTERNAL_FORMULA.matcher(text(f)).find(),"External formula");
    }
    private static Table readTable(Document doc,String name,List<String> shared) throws IOException {
        require(S.equals(doc.getDocumentElement().getNamespaceURI()),"Worksheet namespace");
        Element sheetData=one(doc.getDocumentElement(),"sheetData");
        int width=HEADERS.get(name).size(); List<List<String>> rows=new ArrayList<>();
        int previous=0; boolean gap=false; long total=0;
        for(Element row:children(sheetData,S,"row")) {
            String rn=row.getAttribute("r");require(rn.matches("[1-9][0-9]{0,5}"),"Invalid row index");
            int index=Integer.parseInt(rn);
            require(index>previous&&index<=MAX_ROWS+2,"Unordered or oversized owned row");
            if(index!=previous+1)gap=true;
            previous=index;
            List<String> cells=new ArrayList<>(Collections.nCopies(width,""));
            Set<Integer> cols=new HashSet<>();
            boolean nonempty=false;
            for(Element cell:children(row,S,"c")) {
                Matcher m=CELL.matcher(cell.getAttribute("r"));require(m.matches(),"Invalid cell coordinate");
                int c=col(m.group(1));
                require(Integer.parseInt(m.group(2))==index&&cols.add(c),"Cell coordinate mismatch");
                String v=value(cell,shared);
                require(c<width||v.isEmpty(),"Extra owned column");
                if(c<width){cells.set(c,v);total+=v.length();nonempty|=!v.isEmpty();}
            }
            require(total<=MAX_CHARS,"Owned sheet text limit");
            if(nonempty){
                require(!gap&&index==rows.size()+1,"Gap in owned table");
                rows.add(cells);
            } else if(index<=rows.size()+1)gap=true;
        }
        require(!rows.isEmpty()&&rows.get(0).equals(HEADERS.get(name)),"Exact owned headers required");
        List<List<String>> data=rows.subList(1,rows.size());
        require(!name.equals("Trip")||data.size()==1,"Exactly one Trip row required");
        return new Table(rows.get(0),data);
    }
    static Parsed read(byte[] bytes) throws IOException {
        Map<String,byte[]> parts=unzip(bytes);
        Map<String,String> paths=workbookPaths(parts);
        List<String> shared=stringTable(parts);
        Map<String,Table> tables=new LinkedHashMap<>();
        boolean dependency=!elements(parse(parts.get("xl/workbook.xml")),S,"definedName").isEmpty();
        for(Map.Entry<String,String> path:paths.entrySet()){
            Document sheet=parse(parts.get(path.getValue()));
            checkExternalFormulas(sheet);
            if(HEADERS.containsKey(path.getKey())) tables.put(path.getKey(),readTable(sheet,path.getKey(),shared));
            else if(!elements(sheet,S,"f").isEmpty())dependency=true;
        }
        validateTables(tables);
        return new Parsed(sha256(bytes),tables,parts,paths,dependency);
    }
    private static void validateTables(Map<String,Table> tables) throws IOException {
        require(tables.keySet().equals(HEADERS.keySet()),"Exact owned tables required");
        int count=0; long chars=0,bytes=0;
        for(Map.Entry<String,List<String>> entry:HEADERS.entrySet()){
            Table t=tables.get(entry.getKey());
            require(t!=null&&t.header.equals(entry.getValue()),"Header mismatch");
            require(!entry.getKey().equals("Trip")||t.rows.size()==1,"Exactly one Trip row");
            if(!entry.getKey().equals("Trip"))count+=t.rows.size();
            for(List<String> row:t.rows){
                require(row.size()==t.header.size(),"Row width");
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
            require(value.matches("[0-9]{1,19}(\\.[0-9]{1,6})?"),"Unsupported numeric export");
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
    static byte[] rewrite(byte[] source,String expectedSourceSha,Map<String,Table> replacement) throws IOException {
        require(source!=null&&expectedSourceSha!=null&&expectedSourceSha.equals(sha256(source)),"Source changed");
        validateTables(replacement);
        Parsed original=read(source);
        Map<String,byte[]> next=new LinkedHashMap<>(original.parts);
        for(String name:HEADERS.keySet()){
            String path=original.sheetPaths.get(name);
            Table old=original.tables.get(name),table=replacement.get(name);
            if(old.rows.equals(table.rows))continue;
            require(old.rows.size()==table.rows.size()||!original.dependentFormulaOrName,
                "Resize blocked: workbook formulas or defined names may depend on range");
            next.put(path,writeTable(original.parts.get(path),old,table));
        }
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream out=new ZipOutputStream(bytes)){
            for(Map.Entry<String,byte[]> e:next.entrySet()){
                out.putNextEntry(new ZipEntry(e.getKey()));out.write(e.getValue());out.closeEntry();
            }
        }
        byte[] exported=bytes.toByteArray();
        require(exported.length<=MAX_INPUT,"Export size limit");
        Parsed checked=read(exported);
        for(String name:HEADERS.keySet())require(checked.tables.get(name).rows.equals(replacement.get(name).rows),"Roundtrip mismatch");
        Set<String> owned=new HashSet<>();for(String name:HEADERS.keySet())owned.add(original.sheetPaths.get(name));
        for(Map.Entry<String,byte[]> e:original.parts.entrySet())if(!owned.contains(e.getKey()))
            require(Arrays.equals(e.getValue(),checked.parts.get(e.getKey())),"Unrelated part changed");
        return exported;
    }
}
