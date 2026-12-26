package dev.loor.pulse;

import java.io.IOException;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

/** Called on the disk worker, which owns the detached sensor buffer. */
final class PartWriter {
    static void write(FileOutputStream file,String header,StringBuilder rows) throws IOException {
        try(GZIPOutputStream out=new GZIPOutputStream(file,16384)){
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.write('\n');
            out.write(rows.toString().getBytes(StandardCharsets.UTF_8));
            out.finish();
            file.getFD().sync();
        }
    }
}
