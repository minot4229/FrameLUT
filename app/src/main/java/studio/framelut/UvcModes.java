package studio.framelut;

/** Format checks shared by the camera driver and the hardware-free tests. */
final class UvcModes {
    // UVCAndroid 1.0.13 maps every uncompressed frame to YUYV. Check the
    // VideoStreaming format descriptor, not just the uncompressed subtype.
    static boolean yuy2(byte[] descriptors){
        boolean streaming=false,found=false;
        for(int p=0;descriptors!=null&&p<descriptors.length;){
            int length=descriptors[p]&255;
            if(length<2||length>descriptors.length-p)return false;
            int type=descriptors[p+1]&255;
            if(type==4){
                streaming=length>=9&&descriptors[p+5]==14&&descriptors[p+6]==2;
            }else if(streaming&&type==0x24&&length>=3&&descriptors[p+2]==4){
                // VS_FORMAT_UNCOMPRESSED. Size doesn't carry the format index,
                // so mixed YUY2 and YUV420 lists cannot be disambiguated safely.
                if(length<27||descriptors[p+5]!='Y'||descriptors[p+6]!='U'||
                        descriptors[p+7]!='Y'||descriptors[p+8]!='2'||descriptors[p+21]!=16)return false;
                found=true;
            }
            p+=length;
        }
        return found;
    }
    static long score(int target,int height,int fps,boolean mjpeg){
        return (height>target?100000000L:0L)+(fps<24?10000000L:0L)
            +10000L*Math.abs(target-height)+(mjpeg?0L:5000L)+100L*Math.abs(fps-30);
    }
    static boolean fallback(int height,int fps,int nextHeight,int nextFps){
        return nextHeight<=720&&nextFps<=30&&
            (nextHeight<height||(nextHeight==height&&nextFps<fps));
    }
}
