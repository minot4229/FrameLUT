package studio.framelut;

/** Sony live-view metadata. All coordinates belong to the image, not the screen.
 * Layout documented by alpha2go, protocol.md (Live view / Metadata). */
final class SonyFocus {
    static final int LIMIT=96;
    static final SonyFocus NONE=new SonyFocus(0,0);
    final int version,bytes;
    int count,locked;
    Box[] boxes;
    private SonyFocus(int version,int bytes){this.version=version;this.bytes=bytes;}
    static final class Box {
        final int group,type,state;
        final float left,top,right,bottom;
        Box(int group,int type,int state,float x,float y,float w,float h){
            this.group=group;this.type=type;this.state=state;
            left=Math.max(0,x-w*.5f);top=Math.max(0,y-h*.5f);
            right=Math.min(1,x+w*.5f);bottom=Math.min(1,y+h*.5f);
        }
    }
    private static int u16(byte[] b,int off){return (b[off]&255)|((b[off+1]&255)<<8);}
    private static int i32(byte[] b,int off){return u16(b,off)|(u16(b,off+2)<<16);}
    static SonyFocus parse(byte[] data,int jpeg,int length){
        if(data.length<16||jpeg<16||length<4||jpeg>data.length-length)return NONE;
        int meta=i32(data,8),size=i32(data,12);
        if(meta<16||size<40||meta>data.length-size)return NONE;
        int end=meta+size;
        if(meta<jpeg+length&&end>jpeg)return NONE;
        int version=u16(data,meta);
        if(version<=0x27||version>0xff)return NONE;
        SonyFocus result=new SonyFocus(version,size);
        int p=meta+40;
        // The first block is reserved, followed by AF, face/eye and tracking.
        for(int group=0;group<(version>=0x65?4:2);group++){
            if(end-p<16)return NONE;
            int maxX=i32(data,p),maxY=i32(data,p+4),n=u16(data,p+8);
            p+=16;
            if(n>(end-p)/24||n>1024)return NONE;
            for(int k=0;k<n;k++,p+=24){
                if(group==0||maxX<=0||maxY<=0||result.count>=LIMIT)continue;
                int type=u16(data,p),state=u16(data,p+2);
                int x=i32(data,p+8),y=i32(data,p+12),h=i32(data,p+16),w=i32(data,p+20);
                if(x<0||x>maxX||y<0||y>maxY||w<=0||h<=0||w>maxX||h>maxY||type==0)continue;
                if(result.boxes==null)result.boxes=new Box[Math.min(LIMIT,(end-p)/24)];
                result.boxes[result.count++]=new Box(group,type,state,
                    x/(float)maxX,y/(float)maxY,w/(float)maxX,h/(float)maxY);
                if(state==2)result.locked++;
            }
        }
        return result;
    }
}
