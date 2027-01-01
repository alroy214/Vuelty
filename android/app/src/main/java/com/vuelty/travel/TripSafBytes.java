package com.vuelty.travel;

import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/** Bounded local document transfer. No URI provider write is an atomic remote compare-and-swap. */
final class TripSafBytes {
    static final int MAX_BYTES=16*1024*1024;
    interface Access {
        String version(String document) throws IOException;
        InputStream read(String document) throws IOException;
        OutputStream writeNew(String document) throws IOException;
    }
    static final class Snapshot {
        final String document,version,sha256;
        private final byte[] content;
        Snapshot(String document,String version,byte[] content) {
            this.document=Objects.requireNonNull(document);
            this.version=Objects.requireNonNull(version);
            this.content=content.clone();
            sha256=hash(content);
        }
        byte[] bytes(){return content.clone();}
        boolean matches(Snapshot other){
            return document.equals(other.document)&&version.equals(other.version)&&sha256.equals(other.sha256);
        }
    }
    enum Result { EXPORTED, STALE, DESTINATION_NOT_EMPTY, INVALID, UNCERTAIN }
    static String hash(byte[] bytes){
        try{
            byte[] raw=MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder out=new StringBuilder(64);
            for(byte b:raw){out.append(Character.forDigit((b>>>4)&15,16));out.append(Character.forDigit(b&15,16));}
            return out.toString();
        }catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static byte[] bounded(InputStream input)throws IOException{
        if(input==null)throw new IOException("DOCUMENT_UNAVAILABLE");
        try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buffer=new byte[8192];int n;
            while((n=in.read(buffer))!=-1){
                if(n<=0||n>buffer.length||out.size()>MAX_BYTES-n)throw new IOException("DOCUMENT_LIMIT");
                out.write(buffer,0,n);
            }
            return out.toByteArray();
        }
    }
    static Snapshot capture(Access a,String document)throws IOException{
        String first=a.version(document);
        byte[] bytes=bounded(a.read(document));
        String last=a.version(document);
        if(first==null||!first.equals(last))throw new IOException("DOCUMENT_CHANGED");
        return new Snapshot(document,first,bytes);
    }
    /** Fresh canonical-workbook export: exactly one new empty destination, with a read-only
     * source freshness guard supplied by the caller. No provider CAS is claimed. */
    static Result exportFresh(Access a,Snapshot newDestination,byte[] payload,java.util.function.BooleanSupplier stillCurrent){
        if(a==null||newDestination==null||payload==null||payload.length==0||
            payload.length>MAX_BYTES||stillCurrent==null)return Result.INVALID;
        final byte[] replacement=payload.clone();
        boolean attempted=false;
        try{
            if(!stillCurrent.getAsBoolean())return Result.STALE;
            if(newDestination.bytes().length!=0)return Result.DESTINATION_NOT_EMPTY;
            Snapshot dest=capture(a,newDestination.document);
            if(dest.bytes().length!=0||!newDestination.matches(dest))return Result.DESTINATION_NOT_EMPTY;
            if(!stillCurrent.getAsBoolean())return Result.STALE;
            attempted=true;
            try(OutputStream out=a.writeNew(dest.document)){
                if(out==null)throw new IOException("DESTINATION_UNAVAILABLE");
                out.write(replacement);out.flush();
            }
            Snapshot after=capture(a,dest.document);
            if(!after.sha256.equals(hash(replacement))||!stillCurrent.getAsBoolean())return Result.UNCERTAIN;
            return Result.EXPORTED;
        }catch(IOException|RuntimeException ex){return attempted?Result.UNCERTAIN:Result.STALE;}
    }
    /** Source never written; only a new empty document returned by CreateDocument may be written once.
     * Provider-side races after the last observation are not preventable by SAF. Readback is required;
     * any write/delivery ambiguity is terminal for this attempt, never retry or delete automatically. */
    static Result exportNew(Access a,Snapshot source,Snapshot newDestination,byte[] payload){
        if(source==null||newDestination==null||source.document.equals(newDestination.document)
            ||payload==null||payload.length==0||payload.length>MAX_BYTES)return Result.INVALID;
        final byte[] replacement=payload.clone();
        boolean attempted=false;
        try{
            if(!source.matches(capture(a,source.document)))return Result.STALE;
            if(newDestination.bytes().length!=0)return Result.DESTINATION_NOT_EMPTY;
            Snapshot dest=capture(a,newDestination.document);
            if(dest.bytes().length!=0||!newDestination.matches(dest))return Result.DESTINATION_NOT_EMPTY;
            attempted=true;
            try(OutputStream out=a.writeNew(dest.document)){
                if(out==null)throw new IOException("DESTINATION_UNAVAILABLE");
                out.write(replacement);out.flush();
            }
            Snapshot after=capture(a,dest.document);
            if(!after.sha256.equals(hash(replacement))||!source.matches(capture(a,source.document)))
                return Result.UNCERTAIN;
            return Result.EXPORTED;
        }catch(IOException|RuntimeException ex){return attempted?Result.UNCERTAIN:Result.STALE;}
    }
}
