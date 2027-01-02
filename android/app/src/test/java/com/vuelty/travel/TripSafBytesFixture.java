package com.vuelty.travel;
import java.io.*;
import java.util.*;
final class TripSafBytesFixture {
    static final class Mem implements TripSafBytes.Access {
        Map<String,byte[]> docs=new HashMap<>();Map<String,String> versions=new HashMap<>();
        int writes=0;boolean fail, corrupt;
        void set(String id,String data,String version){docs.put(id,data.getBytes(java.nio.charset.StandardCharsets.UTF_8));versions.put(id,version);}
        public String version(String id)throws IOException{if(!docs.containsKey(id))throw new IOException();return versions.get(id);}
        public InputStream read(String id)throws IOException{return new ByteArrayInputStream(docs.get(id));}
        public OutputStream writeNew(String id){writes++;return new ByteArrayOutputStream(){
            public void close()throws IOException{docs.put(id,corrupt?new byte[]{0}:toByteArray());versions.put(id,"written");if(fail)throw new IOException();}
        };}
    }
    static void eq(Object expected,Object actual){if(!Objects.equals(expected,actual))throw new AssertionError(expected+" != "+actual);}
    static void tests()throws Exception{
        Mem m=new Mem();m.set("source","original","v1");m.set("new","","v1");
        TripSafBytes.Snapshot source=TripSafBytes.capture(m,"source"), dest=TripSafBytes.capture(m,"new");
        byte[] payload="replacement".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        eq(TripSafBytes.Result.INVALID,TripSafBytes.exportNew(m,source,source,payload));eq(0,m.writes);
        m.set("source","changed","v1");eq(TripSafBytes.Result.STALE,TripSafBytes.exportNew(m,source,dest,payload));eq(0,m.writes);
        m.set("source","original","v2");eq(TripSafBytes.Result.STALE,TripSafBytes.exportNew(m,source,dest,payload));eq(0,m.writes);
        m.set("source","original","v1");m.set("new","unexpected","v1");eq(TripSafBytes.Result.DESTINATION_NOT_EMPTY,TripSafBytes.exportNew(m,source,dest,payload));eq(0,m.writes);
        m.set("new","","v1");eq(TripSafBytes.Result.EXPORTED,TripSafBytes.exportNew(m,source,dest,payload));eq(1,m.writes);
        eq("original",new String(m.docs.get("source"),java.nio.charset.StandardCharsets.UTF_8));
        eq(TripSafBytes.Result.DESTINATION_NOT_EMPTY,TripSafBytes.exportNew(m,source,dest,payload));eq(1,m.writes);
        m.set("new","","v1");m.fail=true;eq(TripSafBytes.Result.UNCERTAIN,TripSafBytes.exportNew(m,source,dest,payload));eq(2,m.writes);
        m.set("new","","v1");m.fail=false;m.corrupt=true;eq(TripSafBytes.Result.UNCERTAIN,TripSafBytes.exportNew(m,source,dest,payload));eq(3,m.writes);
        byte[] copy=source.bytes();copy[0]=0;eq(TripSafBytes.hash(m.docs.get("source")),source.sha256);
        try{TripSafBytes.bounded(new ByteArrayInputStream(new byte[TripSafBytes.MAX_BYTES+1]));throw new AssertionError();}
        catch(IOException expected){}
        try{TripSafBytes.capture(new TripSafBytes.Access(){int n;public String version(String d){return ""+(n++);}public InputStream read(String d){return new ByteArrayInputStream(new byte[]{1});}public OutputStream writeNew(String d){throw new AssertionError();}},"source");throw new AssertionError();}
        catch(IOException expected){}
    }
    static void freshTests()throws Exception{
        Mem m=new Mem();m.set("new","","v1");
        TripSafBytes.Snapshot dest=TripSafBytes.capture(m,"new");
        byte[] payload="fresh-workbook".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        eq(TripSafBytes.Result.INVALID,TripSafBytes.exportFresh(m,dest,new byte[0],()->true));
        eq(TripSafBytes.Result.STALE,TripSafBytes.exportFresh(m,dest,payload,()->false));eq(0,m.writes);
        int[] check={0};
        eq(TripSafBytes.Result.STALE,TripSafBytes.exportFresh(m,dest,payload,()->++check[0]==1));eq(0,m.writes);
        m.set("new","existing","v1");
        eq(TripSafBytes.Result.DESTINATION_NOT_EMPTY,TripSafBytes.exportFresh(m,dest,payload,()->true));eq(0,m.writes);
        m.set("new","","v2");
        eq(TripSafBytes.Result.DESTINATION_NOT_EMPTY,TripSafBytes.exportFresh(m,dest,payload,()->true));eq(0,m.writes);
        m.set("new","","v1");
        eq(TripSafBytes.Result.EXPORTED,TripSafBytes.exportFresh(m,dest,payload,()->true));eq(1,m.writes);
        eq(TripSafBytes.Result.DESTINATION_NOT_EMPTY,TripSafBytes.exportFresh(m,dest,payload,()->true));eq(1,m.writes);
        m.set("new","","v1");check[0]=0;
        eq(TripSafBytes.Result.UNCERTAIN,TripSafBytes.exportFresh(m,dest,payload,()->++check[0]<3));eq(2,m.writes);
        m.set("new","","v1");m.corrupt=true;
        eq(TripSafBytes.Result.UNCERTAIN,TripSafBytes.exportFresh(m,dest,payload,()->true));eq(3,m.writes);
        m.set("new","","v1");m.corrupt=false;m.fail=true;
        eq(TripSafBytes.Result.UNCERTAIN,TripSafBytes.exportFresh(m,dest,payload,()->true));eq(4,m.writes);
    }
    public static void main(String[] args)throws Exception{tests();freshTests();System.out.println("TripSafBytes fixture PASS");}
}
