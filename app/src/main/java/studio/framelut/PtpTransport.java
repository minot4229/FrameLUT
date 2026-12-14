package studio.framelut;

import java.io.Closeable;
import java.io.IOException;

/** One ordered transaction stream, carried over USB or PTP/IP. */
interface PtpTransport extends Closeable {
    PtpWire.Result request(int opcode,byte[] send,int maxReceive,int...params) throws IOException;
    long eventCounter();
    @Override void close();
}
