package studio.framelut;

import java.util.ArrayDeque;

/** Single USB reader, one replaceable pending frame and a fixed number of decoders. */
final class MjpegQueue {
    static final class Frame {
        final byte[] data;
        final int length;
        final long sequence;
        Frame(byte[] data,int length,long sequence){
            this.data=data;this.length=length;this.sequence=sequence;
        }
    }
    private final ArrayDeque<byte[]> free=new ArrayDeque<>();
    private Frame pending;
    private long sequence;
    private boolean closed;

    // Transfer ownership, returning a different buffer to fill. A buffer in
    // use by a decoder can never be returned to the reader until release().
    synchronized byte[] offer(byte[] jpeg,int length){
        if(closed)return jpeg;
        byte[] next=pending!=null?pending.data:free.pollFirst();
        pending=new Frame(jpeg,length,++sequence);
        notify();
        return next!=null?next:new byte[jpeg.length];
    }
    synchronized Frame take()throws InterruptedException{
        while(!closed&&pending==null)wait();
        Frame next=pending;
        pending=null;
        return next;
    }
    synchronized void release(Frame frame){
        if(!closed)free.addLast(frame.data);
    }
    synchronized void close(){
        closed=true;
        pending=null;
        free.clear();
        notifyAll();
    }
}
