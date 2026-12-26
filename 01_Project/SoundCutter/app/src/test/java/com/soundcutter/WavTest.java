package com.soundcutter;
import java.io.*; import java.nio.file.Files;
public class WavTest {
    static void check(boolean b, String m){ if(!b) throw new AssertionError(m); }
    public static void main(String[] a) throws Exception {
        File src=File.createTempFile("src",".wav"), dst=File.createTempFile("dst",".wav");
        try(FileOutputStream o=new FileOutputStream(src)){
            o.write(Wav.header(0));
            for(int i=0;i<Wav.RATE*3;i++){int v=i<Wav.RATE?0:i<Wav.RATE*2?16000:-32768;
                for(int c=0;c<2;c++){o.write(v&0xff);o.write((v>>8)&0xff);}}
        }
        Wav.finish(src);
        check(Wav.durationMs(src)==3000,"duration");
        Wav.trim(src,dst,1000,2000);
        check(Wav.durationMs(dst)==1000,"trim len "+Wav.durationMs(dst));
        byte[] d=Files.readAllBytes(dst.toPath());
        check((short)((d[44]&255)|(d[45]<<8))==16000,"first sample");
        check((short)((d[d.length-2]&255)|(d[d.length-1]<<8))==16000,"last sample");
        float[] p=Wav.peaks(src,3);
        check(p[0]==0f&&p[1]>0.48f&&p[1]<0.5f&&p[2]==1f,"peaks "+p[0]+" "+p[1]+" "+p[2]);
        Wav.trim(src,dst,2500,9999); check(Wav.durationMs(dst)==500,"clamp");
        try{Wav.trim(src,dst,2000,2000);check(false,"empty");}catch(IOException expected){}
        System.out.println("WAV TEST OK");
    }
}
