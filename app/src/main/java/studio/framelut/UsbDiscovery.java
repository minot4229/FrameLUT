package studio.framelut;

/** USB_STATE is an optional hint. Only the device list can establish discovery. */
final class UsbDiscovery {
    enum State { DETECTED, UNAVAILABLE, PERIPHERAL, HOST_WAITING, HOST_EMPTY, IDLE, UNKNOWN }
    enum Target { NONE, REMOTE, VIDEO }
    private Target target=Target.NONE;
    private long hostSince=-1;
    private long deadline;

    // Only the active sheet can arm this one-shot request. A transient HID
    // identity or an unrelated capture device must not consume it.
    void arm(long now,Target value){target=value;deadline=now+120000;}
    void cancel(){target=Target.NONE;deadline=0;}
    Target target(){return target;}
    boolean armed(long now){return target!=Target.NONE&&now<deadline;}
    boolean matches(long now,boolean focused,int vendor,boolean remote,boolean streaming){
        if(!armed(now)||!focused||vendor!=0x054c||remote==streaming)return false;
        return target==Target.REMOTE?remote:streaming;
    }

    State sample(long now,boolean available,Boolean host,Boolean connected,int count){
        if(count>0||!available||!Boolean.TRUE.equals(host))hostSince=-1;
        if(count>0)return State.DETECTED;
        if(!available)return State.UNAVAILABLE;
        if(Boolean.TRUE.equals(host)){
            if(hostSince<0)hostSince=now;
            return now-hostSince<5000?State.HOST_WAITING:State.HOST_EMPTY;
        }
        if(Boolean.TRUE.equals(connected))return State.PERIPHERAL;
        return host!=null&&connected!=null?State.IDLE:State.UNKNOWN;
    }
}
