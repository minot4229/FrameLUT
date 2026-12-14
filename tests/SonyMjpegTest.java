package studio.framelut;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import javax.imageio.ImageIO;

public class SonyMjpegTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static byte[] descriptors(){
        ByteBuffer b=ByteBuffer.allocate(192).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{9,4,2,0,1,14,1,0,0, 5,0x24,1,0x10,1});
        b.put(new byte[]{9,4,3,0,1,14,2,0,0,11,0x24,6,2,2,1,1,0,0,0,0});
        for(int i=1;i<=2;i++){
            b.put(new byte[]{34,0x24,7,(byte)i,0});
            b.putShort((short)(i==1?1920:1280)).putShort((short)(i==1?1080:720));
            b.putInt(0).putInt(0).putInt(4<<20).putInt(333333);
            b.put((byte)2).putInt(400000).putInt(333333);
        }
        return Arrays.copyOf(b.array(),b.position());
    }
    static void probe()throws Exception{
        byte[] raw=descriptors();
        check(SonyMjpeg.select(null,3,720)==null);
        check(SonyMjpeg.select(raw,2,720)==null);
        check(SonyMjpeg.select(Arrays.copyOf(raw,raw.length-1),3,720)==null);
        check(SonyMjpeg.select(raw,3,1080).frame==1);
        SonyMjpeg.Mode m=SonyMjpeg.select(raw,3,720);
        check(m.format==2&&m.frame==2&&m.width==1280&&m.height==720&&m.fps()==30&&m.controlLength==34);
        for(int len:new int[]{26,34,48,0}){
            int[] step={0};
            byte[] reply=SonyMjpeg.negotiate(m,(request,selector,data)->{
                ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
                switch(step[0]++){
                    case 0:
                        check(request==0x85&&selector==1&&data.length==2);
                        if(len==0)return -1;
                        b.putShort((short)len);break;
                    case 1:
                        check(request==1&&selector==1&&data.length==(len==0?34:len));
                        check(data[0]==1&&data[2]==2&&data[3]==2&&b.getInt(4)==333333);break;
                    case 2:
                        check(request==0x81&&selector==1);
                        data[2]=2;data[3]=2;b.putInt(4,400000).putInt(22,131072);break;
                    case 3:
                        check(request==1&&selector==2&&b.getInt(22)==131072&&b.getInt(4)==400000);break;
                    default:throw new AssertionError();
                }
                return data.length;
            });
            check(step[0]==4&&SonyMjpeg.payload(reply)==131072&&SonyMjpeg.fps(reply,m)==25);
        }
        for(int fail=1;fail<=4;fail++){
            int failure=fail;int[] step={0};
            try{
                SonyMjpeg.negotiate(m,(request,selector,data)->{
                    if(step[0]++==0)return -1;
                    if(step[0]==failure+1)return -1;
                    if(request==0x81&&failure!=4){data[2]=2;data[3]=2;}
                    return data.length;
                });
                throw new AssertionError();
            }catch(IOException expected){check(step[0]==(fail==4?3:fail+1));}
        }
    }
    static void packets()throws Exception{
        // Real JPEG, split across payloads with 12-byte headers, and across
        // multiple smaller reads. Simulate FID, EOF, short packets and ZLP.
        BufferedImage image=new BufferedImage(1280,720,BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<720;y++)for(int x=0;x<1280;x++)image.setRGB(x,y,(x*73517+y*91963)&0xffffff);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        check(ImageIO.write(image,"jpeg",out));
        byte[] jpeg=out.toByteArray();
        for(int payload:new int[]{8192,32768,131072})for(int chunk:new int[]{16384,32768}){
            SonyMjpeg.Frames f=new SonyMjpeg.Frames(payload);
            ByteBuffer input=chunk==32768?ByteBuffer.allocateDirect(chunk):ByteBuffer.allocate(chunk);
            int result=0;
            for(int p=0;p<jpeg.length;){
                int n=Math.min(payload-12,jpeg.length-p);
                byte[] part=new byte[n+12];part[0]=12;
                part[1]=(byte)(p+n==jpeg.length?0x8f:0x8d);
                System.arraycopy(jpeg,p,part,12,n);p+=n;
                for(int j=0;j<part.length;){
                    int request=f.request(chunk),count=Math.min(part.length-j,request);
                    check(request>0&&result==0);
                    input.clear();input.put(part,j,count);input.flip();
                    result=f.read(input,count,request);j+=count;
                }
                if(part.length<payload&&part.length%chunk==0)result=f.read(ByteBuffer.allocate(0),0,f.request(chunk));
            }
            check(Arrays.equals(Arrays.copyOf(f.jpeg,result),jpeg)&&f.invalid==0);
            check(ImageIO.read(new ByteArrayInputStream(f.jpeg,0,result)).getHeight()==720);
        }
        SonyMjpeg.Frames f=new SonyMjpeg.Frames(64);
        ByteBuffer full=ByteBuffer.wrap(new byte[]{2,2,-1,-40,-1,1,-1,-39});
        check(f.read(full,8,8)==0);
        check(f.read(ByteBuffer.allocate(0),0,16)==6);
        check(f.read(full,8,16)==6);
        check(f.read(ByteBuffer.wrap(new byte[]{12,2,0}),3,16)==0);
        check(f.read(ByteBuffer.wrap(new byte[]{2,0x42,-1,-40,-1,-39}),6,16)==0);
        check(f.read(ByteBuffer.wrap(new byte[]{2,0,-1,-40,-1}),5,16)==0);
        check(f.read(ByteBuffer.wrap(new byte[]{2,3,0,-1,-39}),5,16)==0);
        check(f.read(full,-1,16)==0);
        check(f.read(full,8,16)==6&&f.invalid>=2);
    }
    public static void main(String[] args)throws Exception{
        probe();packets();
        System.out.println("PASS: A7M5 MJPEG modes, probe/commit, split JPEG, short packets, errors and recovery");
    }
}
