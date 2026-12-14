package studio.framelut;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Read-only Sony Remote client. Call watch once, on a worker, after PTP/IP
 * and camera authentication. Wire layouts: alpha2go v0.3.0 docs/protocol.md.
 * Only published content in the selected card slot is eligible for download.
 */
public final class SonyPhotos {
    public interface Sink {
        void status(String text);
        void received(String name, byte[] jpeg) throws IOException;
        boolean stopped();
    }

    private static final int OK=0x2001, BUSY=0x2019;
    private static final int DATES=0x923b, PAGE=0x923c, READ=0x923d;
    private static final int PAGE_SIZE=100, MAX_PAGES=10000;
    private static final int LIMIT=64*1024*1024, BLOCK=4*1024*1024;
    private static final long QUIET_MS=800, POLL_MS=1800;
    private final PtpTransport wire;
    private final SonyLive live;
    private final Sink sink;
    private int slot;
    private long cursor;
    private String lastStatus;

    public SonyPhotos(PtpWire wire,Sink sink){this(wire,sink,null);}
    SonyPhotos(PtpTransport wire,Sink sink,SonyLive live){
        this.wire=wire;
        this.sink=sink;
        this.live=live;
    }

    private static long now(){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());}
    private void status(String text){
        if(!text.equals(lastStatus)){lastStatus=text;sink.status(text);}
    }

    private static final class Cancelled extends IOException {}
    private void checkStop() throws InterruptedException,Cancelled {
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        if(sink.stopped())throw new Cancelled();
    }

    // No data is sent to the camera. The socket layer owns per-request deadlines.
    private byte[] read(int op,int max,int...args) throws IOException,InterruptedException {
        for(int retry=0;;retry++){
            checkStop();
            PtpWire.Result r=wire.request(op,null,max,args);
            if(r.code==OK){
                if(r.data.length>max)throw badData();
                return r.data;
            }
            if(r.code==BUSY && retry<2){
                Thread.sleep(450L*(retry+1));
                continue;
            }
            if(op==DATES && (r.code==0x2013||r.code==0x201d))
                throw new IOException("请确认卡槽 "+slot+" 已插卡并可读取");
            if(r.code==0x2005 && op>=DATES)
                throw new IOException("当前无法读取相机目录，请退出菜单和回放后重连，或使用 FTP");
            if(r.code==BUSY)throw new IOException("相机忙，请等待写卡完成后重连");
            throw new IOException(String.format(Locale.ROOT,"相机拒绝请求 %04X（%04X）",op,r.code));
        }
    }

    private static IOException badData(){return new IOException("相机返回的数据不完整或格式不支持");}

    /** Bounds are checked before advancing or allocating, including unsigned counts. */
    private static final class Fields {
        final ByteBuffer b;
        Fields(byte[] data){b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);}
        void require(int n)throws IOException{if(n<0||n>b.remaining())throw badData();}
        void skip(int n)throws IOException{require(n);b.position(b.position()+n);}
        int word()throws IOException{require(2);return b.getShort()&65535;}
        int integer()throws IOException{require(4);return b.getInt();}
        long wide()throws IOException{require(8);return b.getLong();}
        int count(int limit)throws IOException{
            int n=integer();
            if(n<0||n>limit)throw badData();
            return n;
        }
        String text()throws IOException{
            require(1);
            int size=(b.get()&255)*2;
            require(size);
            String value=new String(b.array(),b.position(),size,StandardCharsets.UTF_16LE);
            skip(size);
            return value.trim();
        }
        int codes(Set<Integer> result)throws IOException{
            int n=count(65536);
            require(2*n);
            if(result==null)skip(2*n);
            else for(int i=0;i<n;i++)result.add(word());
            return n;
        }
    }

    static Set<Integer> operations(byte[] data)throws IOException{
        Fields f=new Fields(data);
        f.skip(2);
        int vendor=f.integer();
        f.skip(2);
        f.text();
        f.skip(2);
        Set<Integer> supported=new HashSet<>();
        f.codes(supported);
        for(int i=0;i<4;i++)f.codes(null);
        String make=f.text();
        if(vendor!=0x11&&!make.toLowerCase(Locale.ROOT).startsWith("sony"))
            throw new IOException("请选择索尼相机的遥控拍摄网络");
        if(!supported.contains(0x9201)||!supported.contains(0x9202))
            throw new IOException("相机未提供 Sony Remote 会话，请检查遥控拍摄功能");
        return supported;
    }

    static boolean ready(byte[] data)throws IOException{
        return ready(data,null);
    }
    private static boolean ready(byte[] data,Set<Integer> properties)throws IOException{
        if(data.length==0)return false;
        Fields f=new Fields(data);
        int version=f.word();
        int codes=f.codes(properties)+f.codes(properties);
        if(codes==0)return false;
        if(version<0x12c)throw new IOException("当前相机不支持第三代 Sony Remote");
        return true;
    }

    private Set<Integer> negotiate()throws IOException,InterruptedException{
        Set<Integer> properties=new HashSet<>();
        read(0x9201,65536,1,0,0);
        read(0x9201,65536,2,0,0);
        long start=now();
        for(int attempt=0;!ready(read(0x9202,512*1024,0x12c,1),properties);attempt++){
            if(attempt>=19||now()-start>5000)throw new IOException("相机仍未就绪，请退出菜单后重新连接");
            Thread.sleep(100);
        }
        read(0x9201,65536,3,0,0);
        return properties;
    }

    static boolean savesToHost(int result,byte[] data){
        int current=SonyHost.value(SonyHost.DESTINATION,result,data);
        return current==SonyHost.HOST||current==SonyHost.BOTH;
    }

    private boolean directTransfer()throws IOException,InterruptedException{
        checkStop();
        PtpWire.Result r=wire.request(SonyHost.PROPERTY,null,65536,SonyHost.DESTINATION);
        for(int retry=0;live!=null&&r.code==BUSY&&retry<3;retry++){
            Thread.sleep(160);checkStop();
            r=wire.request(SonyHost.PROPERTY,null,65536,SonyHost.DESTINATION);
        }
        if(live!=null){
            int current=SonyHost.value(SonyHost.DESTINATION,r.code,r.data);
            if(current==SonyHost.BOTH)return true;
            if(current==SonyHost.HOST)throw new IOException("请选「目的地＋拍摄装置」让原片同时保留在相机卡上");
            if(current!=SonyHost.CARD)throw new IOException("无法确认遥控保存目的地，请退出机身菜单并重连");
        }
        if(savesToHost(r.code,r.data))
            throw new IOException("请把遥控拍摄设置里的静态影像保存目的地改为『仅拍摄装置』后重连");
        return false;
    }

    static int checkDates(byte[] data)throws IOException{
        Fields f=new Fields(data);
        int n=f.count(1000000);
        f.require(8*n);
        return n;
    }

    static final class Shot {
        final int content,groupType,group,file,bytes;
        final long time,sequence;
        final String name;
        Shot(int id,int type,int groupId,long created,long number,int fileId,int size,String filename){
            content=id;groupType=type;group=groupId;time=created;sequence=number;
            file=fileId;bytes=size;name=filename;
        }
        boolean grouped(){return group!=0 && group!=-1;}
    }

    static final class Page {
        int count;
        long end;
        final List<Shot> entries=new ArrayList<>();
    }

    static Page parsePage(byte[] data)throws IOException{
        Fields f=new Fields(data);
        f.skip(0x90);
        Page page=new Page();
        page.count=f.count(PAGE_SIZE);
        for(int i=0;i<page.count;i++){
            int type=f.integer(),id=f.integer();
            long number=((long)f.integer()<<32)|(f.integer()&0xffffffffL);
            int groupType=f.integer(),groupId=f.integer();
            f.skip(4);
            long created=f.wide();
            // Only timestamps actually returned in this slot may become page cursors.
            if(created<0 || created>253402300799999L)throw badData();
            page.end=created;
            f.skip(32); // modified UTC, local times, rating, protection
            boolean dummy=f.integer()!=0;
            f.skip(f.count(data.length));
            int files=f.count(256);
            Shot chosen=null;
            for(int j=0;j<files;j++){
                int file=f.word();
                f.skip(2);
                int length=f.count(4096);
                int path=f.b.position();
                f.skip(length);
                int format=f.integer();
                long size=f.wide();
                f.skip(32); // UMID is not needed
                if(f.integer()!=0)f.skip(8);
                if(f.integer()!=0)f.skip(76);
                if(f.integer()!=0)f.skip(16);
                if(type!=1||dummy||chosen!=null||format!=0x3801||size<=0||created==0)continue;
                while(length>0&&data[path+length-1]==0)length--;
                String name=new String(data,path,length,StandardCharsets.UTF_8);
                name=name.substring(Math.max(name.lastIndexOf('/'),name.lastIndexOf('\\'))+1);
                if(name.isEmpty()||name.length()>128||name.indexOf('\0')>=0)name="Camera.JPG";
                chosen=new Shot(id,groupType,groupId,created,number,file,
                        size>LIMIT?-1:(int)size,name);
            }
            if(chosen!=null)page.entries.add(chosen);
            else if(!dummy&&created>0)
                page.entries.add(new Shot(id,groupType,groupId,created,number,-1,0,null));
        }
        return page;
    }

    /**
     * A high-water timestamp plus identities at that instant suffice when the camera
     * returns its chronological pages. No old file names or contents are kept.
     */
    static final class Selection {
        final boolean lastOnly;
        private long newest=-1,changedAt;
        private final Set<Integer> atNewest=new HashSet<>();
        private Shot pending;
        private final List<Shot> ready=new ArrayList<>();
        boolean oversized,missing;
        Selection(boolean lastOnly){this.lastOnly=lastOnly;}

        void accept(Page page,boolean baseline,long wall)throws IOException{
            page.entries.sort(Comparator.comparingLong((Shot s)->s.time)
                    .thenComparingLong(s->s.sequence)
                    .thenComparingLong(s->s.content&0xffffffffL));
            for(Shot s:page.entries){
                if(s.time<newest)continue;
                if(s.time>newest){newest=s.time;atNewest.clear();}
                // An in-progress RAW+JPEG shot may initially publish just its RAW.
                if(!baseline&&s.name==null){
                    if(!atNewest.contains(s.content))missing=true;
                    continue;
                }
                if(!atNewest.add(s.content)||baseline)continue;
                if(s.bytes<0){oversized=true;continue;}
                if(lastOnly){
                    if(pending!=null&&!sameBurst(pending,s))ready.add(pending);
                    pending=s;
                    changedAt=wall;
                }else ready.add(s);
                if(ready.size()>4096)throw new IOException("新增文件过多，请重新连接并建立基线");
            }
        }
        private boolean sameBurst(Shot a,Shot b){
            if(a.grouped()||b.grouped())return a.grouped()&&b.grouped()&&a.group==b.group&&a.groupType==b.groupType;
            return b.time-a.time<QUIET_MS;
        }
        boolean waiting(){return pending!=null;}
        List<Shot> take(long wall){
            if(pending!=null&&wall-changedAt>=QUIET_MS){ready.add(pending);pending=null;}
            ArrayList<Shot> out=new ArrayList<>(ready);
            ready.clear();
            return out;
        }
    }

    private void scan(Selection selection,boolean baseline)throws IOException,InterruptedException{
        // The date operation must precede a listing. Some cameras never answer a
        // contents request on an empty card, even when the slot itself is valid.
        int n=checkDates(read(DATES,8*1000000+4,slot));
        if(n==0){
            if(selection.newest>=0)throw new IOException("卡内目录已变更，请重新连接");
            return;
        }
        long start=now(),after=cursor;
        for(int pageNo=0;pageNo<MAX_PAGES;pageNo++){
            if(now()-start>120000)throw new IOException("读取目录超时，请检查存储卡或改用 FTP");
            Page page=parsePage(read(PAGE,8*1024*1024,(int)after,(int)(after>>>32),PAGE_SIZE,slot,0));
            selection.accept(page,baseline,now());
            // Revisit the last nonempty page even if it was exactly full. Its last
            // entry may gain a JPEG without a new timestamp or content ID.
            if(page.count>0)cursor=after;
            if(page.count<PAGE_SIZE)return;
            if(page.end<=after)throw new IOException("相机目录分页停滞，请重新连接");
            after=page.end;
        }
        throw new IOException("目录超过扫描上限，请改用 FTP");
    }

    static int[] chunkParams(Shot shot,int slot,int offset)throws IOException{
        if(slot<1||slot>2||shot.file<0||shot.file>0xffff||shot.bytes>LIMIT||offset<0||offset>=shot.bytes)
            throw badData();
        int remaining=shot.bytes-offset;
        int length=remaining>BLOCK?BLOCK:remaining|Integer.MIN_VALUE;
        return new int[]{shot.content,(slot<<24)|shot.file,offset,0,length};
    }

    static void verifyJpeg(byte[] data)throws IOException{
        int n=data.length;
        if(n<4||(data[0]&255)!=255||(data[1]&255)!=216||(data[n-2]&255)!=255||(data[n-1]&255)!=217)
            throw new IOException("收到的 JPEG 不完整，请检查相机连接");
    }

    private void download(Shot photo)throws IOException,InterruptedException{
        checkStop();
        if(photo.bytes<4||photo.bytes>LIMIT)throw badData();
        byte[] bytes=new byte[photo.bytes];
        int offset=0,requests=0;
        long start=now();
        while(offset<bytes.length){
            if(++requests>128||now()-start>120000)throw new IOException("接收照片超时，请在相机附近重连");
            int[] params=chunkParams(photo,slot,offset);
            int count=params[4]&Integer.MAX_VALUE;
            byte[] block=read(READ,count,params);
            if(block.length==0||block.length>count)throw badData();
            System.arraycopy(block,0,bytes,offset,block.length);
            offset+=block.length;
        }
        verifyJpeg(bytes);
        checkStop();
        sink.received(photo.name,bytes);
    }

    public void watch(int slot,boolean lastOnly)throws IOException,InterruptedException{
        if(slot!=1&&slot!=2)throw new IllegalArgumentException("请选择卡槽 1 或 2");
        this.slot=slot;
        cursor=0;
        boolean opened=false;
        try{
            status("正在确认相机能力");
            Set<Integer> ops=operations(read(0x1001,1024*1024));
            checkStop();
            PtpWire.Result session=wire.request(0x1002,null,0,1);
            if(session.code!=OK)throw new IOException("无法打开相机会话，请先退出其他联机应用");
            opened=true;
            Set<Integer> properties=negotiate();
            if(live!=null)live.readInfo(ops.contains(SonyInfo.ALL));
            if(live!=null&&ops.contains(SonyHost.PROPERTY)&&properties.contains(SonyHost.QUALITY)){
                checkStop();
                wire.request(SonyHost.PROPERTY,null,65536,SonyHost.QUALITY);
            }
            if(ops.contains(SonyHost.PROPERTY)&&directTransfer()){
                new SonyHost(wire,sink,live).watch();
                return;
            }
            if(!ops.contains(DATES)||!ops.contains(PAGE)||!ops.contains(READ)){
                if(live==null)throw new IOException("相机未提供遥控读卡功能，请使用 FTP 接收");
                status("仅取景 · 机身未提供 USB 读卡功能");
                while(!sink.stopped()){checkStop();live.tick();}
                return;
            }
            status("正在建立卡槽 "+slot+" 的照片基线");
            Selection selection=new Selection(lastOnly);
            long events=wire.eventCounter();
            scan(selection,true);
            String idle="卡槽 "+slot+" 已就绪，等待拍摄";
            status(idle);
            while(!sink.stopped()){
                long deadline=now()+(selection.waiting()?QUIET_MS:live==null?POLL_MS:1100);
                long maxWait=now()+POLL_MS;
                for(;;){
                    checkStop();
                    long current=wire.eventCounter();
                    if(current!=events){
                        events=current;
                        deadline=live==null?now()+QUIET_MS:Math.min(maxWait,now()+QUIET_MS);
                    }
                    if(now()>=deadline)break;
                    // The USB PTP session is serial. Finish each preview request before
                    // reading the card and let downloads preempt the next live frame.
                    if(live!=null)live.tick();else Thread.sleep(100);
                }
                scan(selection,false);
                if(selection.oversized)status("已跳过超过 64 MB 的照片");
                else if(selection.missing)status("未找到新 JPEG，请检查相机格式");
                selection.missing=selection.oversized=false;
                List<Shot> files=selection.take(now());
                if(!files.isEmpty()){
                    status("正在接收新照片");
                    for(Shot shot:files)download(shot);
                    status(idle);
                }
            }
        }catch(Cancelled ignored){
            // USB can finish a session between reads. The Wi-Fi link closes on cancel.
            opened=opened&&live!=null;
        }catch(InterruptedException e){
            opened=false;
            throw e;
        }catch(SocketTimeoutException e){
            throw new IOException("相机响应超时，请退出菜单或回放后重连",e);
        }finally{
            if(opened&&(live!=null||!sink.stopped())&&!Thread.currentThread().isInterrupted()){
                try{wire.request(0x1003,null,0);}catch(IOException ignored){}
            }
            wire.close();
        }
    }
}
