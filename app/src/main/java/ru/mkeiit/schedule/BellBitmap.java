package ru.mkeiit.schedule;

import android.graphics.*;
import java.io.*;

/** A bounded overview shared by both views, with detailed regions decoded on demand. */
final class BellBitmap {
    final Bitmap bitmap;
    final int width,height,sampleSize;
    private final File original;
    private BellBitmap(Bitmap bitmap,int width,int height,File original,int sampleSize){
        this.bitmap=bitmap;this.width=width;this.height=height;this.original=original;this.sampleSize=sampleSize;
    }
    static int sample(int width,int height,long pixels){
        int n=1;
        // Round up to account for a decoder retaining the last partial row or column.
        while((long)(1+(width-1)/n)*(1+(height-1)/n)>pixels || 1+(Math.max(width,height)-1)/n>4096)n*=2;
        return n;
    }
    private static boolean validSize(int width,int height){
        return width>0 && height>0 && (long)width*height<=25000000L;
    }
    // Bounds alone are available even if a transfer stops inside the pixels.
    // ImageDecoder rejects partial images by default. Check only a small sample
    // of a new download before replacing the last working offline original.
    static void validate(byte[] bytes)throws IOException{
        if(bytes==null || bytes.length==0)throw new IOException("Отсутствует изображение звонков");
        Bitmap preview=ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes),(decoder,info,source)->{
            int width=info.getSize().getWidth(),height=info.getSize().getHeight();
            if(!validSize(width,height))throw new IllegalArgumentException("Некорректный размер изображения");
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetSampleSize(sample(width,height,65536));
        });
        preview.recycle();
    }
    static BellBitmap load(File file,long screenPixels){
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(file.getPath(),options);
        int width=options.outWidth,height=options.outHeight;
        if(!validSize(width,height))return null;
        long budget=Math.min(4000000L,Math.min(Runtime.getRuntime().maxMemory()/48,Math.max(1000000,screenPixels*2)));
        options.inJustDecodeBounds=false;options.inSampleSize=sample(width,height,budget);
        Bitmap bitmap=BitmapFactory.decodeFile(file.getPath(),options);
        return bitmap==null?null:new BellBitmap(bitmap,width,height,file,options.inSampleSize);
    }
    Bitmap detail(Rect area){
        int size=sample(area.width(),area.height(),2000000);
        if(size>=sampleSize)return null;
        BitmapRegionDecoder decoder=null;
        try{
            decoder=BitmapRegionDecoder.newInstance(original.getPath());
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=size;
            return decoder.decodeRegion(area,opts);
        }catch(IOException|RuntimeException e){return null;}
        finally{if(decoder!=null)decoder.recycle();}
    }
}
