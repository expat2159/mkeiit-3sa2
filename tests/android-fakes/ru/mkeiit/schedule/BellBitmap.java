package ru.mkeiit.schedule;

/** Transport tests use byte markers. OfflineRefreshTest covers real Android codecs. */
final class BellBitmap {
    static void validate(byte[] bytes)throws java.io.IOException{
        if(bytes==null || bytes.length==0)throw new java.io.IOException("no image");
    }
}
