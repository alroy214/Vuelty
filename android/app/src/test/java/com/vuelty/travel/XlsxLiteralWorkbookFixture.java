package com.vuelty.travel;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** Synthetic executable fixture; no real workbook data or network. */
final class XlsxLiteralWorkbookFixture {
    private static final String S="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String R="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String P="http://schemas.openxmlformats.org/package/2006/relationships";
    private static final List<String> NAMES=Arrays.asList("Trip","Vuelty Sync","Stays","Budget","Checklist");
    private static void check(boolean condition,String reason) { if(!condition)throw new AssertionError(reason); }
    private static String x(String value){return value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");}
    private static String col(int i){return (i<26?"":String.valueOf((char)('A'+i/26-1)))+(char)('A'+i%26);}
    private static List<String> values(String name) {
        if(name.equals("Trip"))return Arrays.asList("synthetic-trip","Trip","2031-06-01","2031-06-03","City","1","","EUR","ALL","vuelty-sync-proposal/1");
        if(name.equals("Budget"))return Arrays.asList("vuelty-sync-proposal/1","synthetic-trip","b1","FOOD","Meals","2","4.5","EUR","","","ESTIMATE","1","false");
        if(name.equals("Checklist"))return Arrays.asList("vuelty-sync-proposal/1","synthetic-trip","c1","=literal not a formula","OPEN","ALL","","","1","false");
        if(name.equals("Stays"))return Arrays.asList("vuelty-sync-proposal/1","synthetic-trip","s1","2031-06-01","2031-06-02","City","Area","ALL","PLAN","1","false");
        return Arrays.asList("vuelty-sync-proposal/1","synthetic-trip","e1","2031-06-01","09:00","Europe/Paris","2031-06-01","10:00","Europe/Paris","Visit","SIGHTSEEING","#086E66","City","","","PLAN","PROPOSED","ALL","true","1","walk","+02:00","+02:00","false","false");
    }
    private static boolean numeric(String key){return Arrays.asList("traveler_count","budget_amount","quantity","unit_price","revision","exchange_rate_ils","actual_amount").contains(key);}
    private static boolean bool(String key){return Arrays.asList("include_default","locked","deleted").contains(key);}
    private static String ownSheet(String name,boolean formula){
        List<String> header=XlsxLiteralWorkbook.headers(name),row=values(name);
        StringBuilder xml=new StringBuilder("<worksheet xmlns=\""+S+"\"><dimension ref=\"A1:"+col(header.size()-1)+"2\"/><sheetData>");
        for(int i=0;i<2;i++){
            xml.append("<row r=\"").append(i+1).append("\" ht=\"20\" customHeight=\"1\">");
            for(int c=0;c<header.size();c++){
                String ref=col(c)+(i+1),v=(i==0?header:row).get(c);
                xml.append("<c r=\"").append(ref).append("\" s=\"1\"");
                if(formula&&i==1&&c==3){xml.append("><f>1+1</f><v>2</v></c>");continue;}
                if(i==1&&numeric(header.get(c))&&!v.isEmpty())xml.append(" t=\"n\"><v>").append(v).append("</v></c>");
                else if(i==1&&bool(header.get(c)))xml.append(" t=\"b\"><v>").append(v.equals("true")?"1":"0").append("</v></c>");
                else xml.append(" t=\"inlineStr\"><is><t xml:space=\"preserve\">").append(x(v)).append("</t></is></c>");
            }
            xml.append("</row>");
        }
        return xml.append("</sheetData></worksheet>").toString();
    }
    private static byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static Map<String,byte[]> fixture(boolean humanFormula,boolean ownFormula){
        Map<String,byte[]> p=new LinkedHashMap<>();
        p.put("[Content_Types].xml",bytes("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/></Types>"));
        p.put("_rels/.rels",bytes("<Relationships xmlns=\""+P+"\"><Relationship Id=\"rId1\" Type=\""+R+"/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>"));
        List<String> names=new ArrayList<>(NAMES);names.add("Human");names.add("Hidden helper");
        StringBuilder book=new StringBuilder("<workbook xmlns=\""+S+"\" xmlns:r=\""+R+"\"><sheets>");
        StringBuilder rels=new StringBuilder("<Relationships xmlns=\""+P+"\">");
        for(int i=0;i<names.size();i++){
            String name=names.get(i),id="rId"+(i+1),path="worksheets/sheet"+(i+1)+".xml";
            book.append("<sheet name=\"").append(name).append("\" sheetId=\"").append(i+1).append("\" r:id=\"").append(id).append("\"").append(name.equals("Hidden helper")?" state=\"hidden\"":"").append("/>");
            rels.append("<Relationship Id=\"").append(id).append("\" Type=\"").append(R).append("/worksheet\" Target=\"").append(path).append("\"/>");
            String data=i<5?ownSheet(name,ownFormula&&i==1):"<worksheet xmlns=\""+S+"\"><sheetData><row r=\"1\"><c r=\"A1\" s=\"1\">"+(humanFormula&&i==5?"<f>SUM(Budget!F2:F2)</f><v>2</v>":"<v>9</v>")+"</c></row></sheetData></worksheet>";
            p.put("xl/"+path,bytes(data));
        }
        p.put("xl/workbook.xml",bytes(book.append("</sheets></workbook>").toString()));
        rels.append("<Relationship Id=\"style\" Type=\""+R+"/styles\" Target=\"styles.xml\"/>");
        p.put("xl/_rels/workbook.xml.rels",bytes(rels.append("</Relationships>").toString()));
        p.put("xl/styles.xml",bytes("<styleSheet xmlns=\""+S+"\"><cellXfs count=\"2\"><xf/><xf/></cellXfs></styleSheet>"));
        return p;
    }
    private static byte[] zip(Map<String,byte[]> parts)throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(ZipOutputStream z=new ZipOutputStream(out)){
            for(Map.Entry<String,byte[]> e:parts.entrySet()){z.putNextEntry(new ZipEntry(e.getKey()));z.write(e.getValue());z.closeEntry();}
        }
        return out.toByteArray();
    }
    private static Map<String,byte[]> unzip(byte[] bytes)throws IOException{
        Map<String,byte[]> p=new HashMap<>();
        try(ZipInputStream z=new ZipInputStream(new ByteArrayInputStream(bytes))){
            ZipEntry e;byte[] buffer=new byte[1024];while((e=z.getNextEntry())!=null){
                ByteArrayOutputStream out=new ByteArrayOutputStream();int n;while((n=z.read(buffer))!=-1)out.write(buffer,0,n);
                p.put(e.getName(),out.toByteArray());
            }
        }return p;
    }
    private interface Throwing {void run()throws Exception;}
    private static void reject(Throwing fn,String reason)throws Exception{
        try{fn.run();throw new AssertionError("Accepted "+reason);}catch(IOException expected){}
    }
    private static Map<String,XlsxLiteralWorkbook.Table> update(XlsxLiteralWorkbook.Parsed original,String table,int field,String value,boolean append){
        Map<String,XlsxLiteralWorkbook.Table> edits=new LinkedHashMap<>(original.tables);
        XlsxLiteralWorkbook.Table t=edits.get(table);
        List<List<String>> rows=new ArrayList<>(t.rows);List<String> changed=new ArrayList<>(rows.get(0));
        changed.set(field,value);
        if(append)rows.add(changed);else rows.set(0,changed);
        edits.put(table,new XlsxLiteralWorkbook.Table(t.header,rows));return edits;
    }

    static void sameShapeRoundTripPreservesHumanParts()throws Exception{
        Map<String,byte[]> parts=fixture(true,false);byte[] original=zip(parts);
        XlsxLiteralWorkbook.Parsed read=XlsxLiteralWorkbook.read(original);
        check(read.tables.size()==5,"five sheets");
        check(read.tables.get("Checklist").rows.get(0).get(3).startsWith("="),"literal formula-like text");
        check(read.tables.get("Budget").rows.get(0).get(5).equals("2"),"numeric");
        check(read.tables.get("Vuelty Sync").rows.get(0).get(18).equals("true"),"boolean");
        Map<String,XlsxLiteralWorkbook.Table> edit=update(read,"Budget",6,"5.25",false);
        byte[] replacement=XlsxLiteralWorkbook.rewrite(original,read.sourceSha256,edit);
        XlsxLiteralWorkbook.Parsed after=XlsxLiteralWorkbook.read(replacement);
        check(after.tables.get("Budget").rows.get(0).get(6).equals("5.25"),"numeric update");
        Map<String,byte[]> next=unzip(replacement);
        for(String part:parts.keySet())if(!part.equals("xl/worksheets/sheet4.xml"))
            check(Arrays.equals(parts.get(part),next.get(part)),"untouched part "+part);
        String xml=new String(next.get("xl/worksheets/sheet4.xml"),StandardCharsets.UTF_8);
        check(xml.contains("s=\"1\"")&&xml.contains("t=\"n\""),"preserved style and numeric cell");
        reject(()->XlsxLiteralWorkbook.rewrite(original,"wrong-sha",edit),"stale source");
        reject(()->XlsxLiteralWorkbook.rewrite(original,read.sourceSha256,update(read,"Budget",2,"b2",true)),"dependent formula resize");
    }
    static void safePlainAppendAndRemoval()throws Exception{
        byte[] original=zip(fixture(false,false));XlsxLiteralWorkbook.Parsed read=XlsxLiteralWorkbook.read(original);
        Map<String,XlsxLiteralWorkbook.Table> edit=update(read,"Budget",2,"b2",true);
        byte[] grown=XlsxLiteralWorkbook.rewrite(original,read.sourceSha256,edit);
        XlsxLiteralWorkbook.Parsed after=XlsxLiteralWorkbook.read(grown);
        check(after.tables.get("Budget").rows.size()==2,"append");
        check(after.tables.get("Budget").rows.get(1).get(2).equals("b2"),"appended ID");
        String xml=new String(unzip(grown).get("xl/worksheets/sheet4.xml"),StandardCharsets.UTF_8);
        check(xml.contains("A3")&&xml.contains("M3")&&xml.contains("s=\"1\""),"appended style and range");
        byte[] shrunk=XlsxLiteralWorkbook.rewrite(grown,after.sourceSha256,read.tables);
        check(XlsxLiteralWorkbook.read(shrunk).tables.get("Budget").rows.size()==1,"clear removed row");
    }
    static void rejectsUnsafeFormats()throws Exception{
        reject(()->XlsxLiteralWorkbook.read(zip(fixture(false,true))),"owned formula");
        Map<String,byte[]> traversal=fixture(false,false);traversal.put("../unsafe.xml",bytes("<x/>"));
        reject(()->XlsxLiteralWorkbook.read(zip(traversal)),"ZIP traversal");
        Map<String,byte[]> dtd=fixture(false,false);dtd.put("xl/other.xml",bytes("<!DOCTYPE x SYSTEM 'file:///secret'><x/>"));
        reject(()->XlsxLiteralWorkbook.read(zip(dtd)),"DTD");
        Map<String,byte[]> macro=fixture(false,false);macro.put("xl/vbaProject.bin",new byte[]{1});
        reject(()->XlsxLiteralWorkbook.read(zip(macro)),"macro");
        Map<String,byte[]> external=fixture(false,false);
        external.put("xl/worksheets/_rels/sheet6.xml.rels",bytes("<Relationships xmlns=\""+P+"\"><Relationship Id=\"x\" Type=\""+R+"/hyperlink\" TargetMode=\"External\" Target=\"https://example.invalid/\"/></Relationships>"));
        reject(()->XlsxLiteralWorkbook.read(zip(external)),"external relationship");
        Map<String,byte[]> externalFormula=fixture(true,false);
        externalFormula.put("xl/worksheets/sheet6.xml",bytes("<worksheet xmlns=\""+S+"\"><sheetData><row r=\"1\"><c r=\"A1\"><f>WEBSERVICE(&quot;https://example.invalid&quot;)</f><v>0</v></c></row></sheetData></worksheet>"));
        reject(()->XlsxLiteralWorkbook.read(zip(externalFormula)),"external formula");
        Map<String,byte[]> duplicate=fixture(false,false);duplicate.put("XL/workbook.xml",duplicate.get("xl/workbook.xml"));
        reject(()->XlsxLiteralWorkbook.read(zip(duplicate)),"case-insensitive duplicate part");
        Map<String,byte[]> oversized=fixture(false,false);oversized.put("xl/large.xml",new byte[XlsxLiteralWorkbook.MAX_PART+1]);
        reject(()->XlsxLiteralWorkbook.read(zip(oversized)),"ZIP expansion");
    }
    static byte[] syntheticWorkbook()throws IOException { return zip(fixture(true,false)); }
    public static void main(String[] args)throws Exception{
        sameShapeRoundTripPreservesHumanParts();
        safePlainAppendAndRemoval();
        rejectsUnsafeFormats();
        System.out.println("XLSX Java synthetic checks PASS: same-shape roundtrip/unchanged parts, plain append/removal, stale SHA/unsafe variants.");
    }
}
