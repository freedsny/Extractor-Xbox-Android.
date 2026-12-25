package io.github.freedsny.xisoextractor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Lee el sistema de archivos de una imagen de disco de Xbox original (XDVDFS).
 * Sirve para imágenes completas (Redump), recortadas (xiso) y de otras generaciones.
 * No depende de Android, así se puede probar en una computadora.
 */
public final class XisoReader {

    /** Acceso aleatorio a los bytes de la imagen. */
    public interface Source {
        /** Lee exactamente len bytes en pos, o lanza IOException. */
        void readFully(long pos, byte[] buf, int off, int len) throws IOException;

        long size() throws IOException;
    }

    /** Un archivo o carpeta dentro de la imagen. */
    public static final class Entry {
        public final String path;      // con "/" entre carpetas, sin "/" al inicio
        public final String name;
        public final boolean directory;
        public final long offset;      // posición de los datos en la imagen
        public final long size;

        Entry(String path, String name, boolean directory, long offset, long size) {
            this.path = path;
            this.name = name;
            this.directory = directory;
            this.offset = offset;
            this.size = size;
        }

        /** Carpeta que contiene esta entrada ("" para la raíz). */
        public String parent() {
            int i = path.lastIndexOf('/');
            return i < 0 ? "" : path.substring(0, i);
        }
    }

    public static final int SECTOR = 2048;
    private static final long HEADER = 0x10000L;
    private static final byte[] MAGIC = "MICROSOFT*XBOX*MEDIA".getBytes(StandardCharsets.US_ASCII);
    /** Dónde empieza la partición del juego: xiso, XGD2, XGD3 y XGD1 (Redump). */
    private static final long[] BASES = {0L, 0x0FD90000L, 0x02080000L, 0x18300000L};
    private static final int PAD = 0xFFFF;
    private static final int ATTR_DIR = 0x10;
    private static final int MAX_DIR_TABLE = 64 * 1024 * 1024;

    private final Source src;
    private final long base;
    private final long rootSector;
    private final long rootSize;

    private XisoReader(Source src, long base, long rootSector, long rootSize) {
        this.src = src;
        this.base = base;
        this.rootSector = rootSector;
        this.rootSize = rootSize;
    }

    /** Busca la cabecera de Xbox en los lugares conocidos. */
    public static XisoReader open(Source src) throws IOException {
        long total = src.size();
        byte[] head = new byte[SECTOR];
        for (long b : BASES) {
            long pos = b + HEADER;
            if (pos + SECTOR > total) continue;
            src.readFully(pos, head, 0, SECTOR);
            if (!startsWith(head, 0, MAGIC)) continue;
            if (!startsWith(head, SECTOR - MAGIC.length, MAGIC)) continue;
            long sector = u32(head, 20);
            long size = u32(head, 24);
            return new XisoReader(src, b, sector, size);
        }
        throw new IOException("Ese archivo no parece una imagen de disco de Xbox.");
    }

    public long partitionStart() {
        return base;
    }

    /** Todas las entradas, cada carpeta antes que su contenido. */
    public List<Entry> list() throws IOException {
        List<Entry> out = new ArrayList<>();
        Set<Long> seenDirs = new HashSet<>();
        readDirectory(rootSector, rootSize, "", out, seenDirs, 0);
        return out;
    }

    private void readDirectory(long sector, long size, String prefix, List<Entry> out,
                               Set<Long> seenDirs, int depth) throws IOException {
        if (size == 0) return;                          // carpeta vacía
        if (depth > 64) throw new IOException("Carpetas demasiado profundas: la imagen parece dañada.");
        if (!seenDirs.add(sector)) throw new IOException("La imagen parece dañada (carpeta repetida).");
        if (size > MAX_DIR_TABLE) throw new IOException("La imagen parece dañada (tabla enorme).");
        long start = base + sector * SECTOR;
        int len = (int) size;
        if (start + len > src.size()) throw new IOException("La imagen está incompleta o dañada.");
        byte[] table = new byte[len];
        src.readFully(start, table, 0, len);

        List<Entry> here = new ArrayList<>();
        walk(table, 0, prefix, here, new HashSet<>(), 0);
        for (Entry e : here) {
            out.add(e);
            if (e.directory) {
                long subSector = (e.offset - base) / SECTOR;
                readDirectory(subSector, e.size, e.path, out, seenDirs, depth + 1);
            }
        }
    }

    /** Recorre el árbol binario de una tabla de carpeta (izquierda, nodo, derecha). */
    private void walk(byte[] t, int off, String prefix, List<Entry> out, Set<Integer> seen, int depth)
            throws IOException {
        if (depth > 4096) throw new IOException("La imagen parece dañada (árbol).");
        // Relleno 0xFF: la entrada sigue al inicio del próximo sector.
        while (off + 2 <= t.length && u16(t, off) == PAD) {
            if (off == 0) return;                       // tabla vacía
            off = (off / SECTOR + 1) * SECTOR;
        }
        if (off + 14 > t.length) return;
        if (!seen.add(off)) return;

        int left = u16(t, off);
        int right = u16(t, off + 2);
        long sector = u32(t, off + 4);
        long size = u32(t, off + 8);
        int attr = t[off + 12] & 0xFF;
        int nameLen = t[off + 13] & 0xFF;
        if (off + 14 + nameLen > t.length) throw new IOException("La imagen parece dañada (nombre).");
        String name = new String(t, off + 14, nameLen, StandardCharsets.ISO_8859_1);
        if (name.isEmpty() || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
            throw new IOException("Nombre de archivo no válido en la imagen: " + name);
        }

        if (left != 0) walk(t, left * 4, prefix, out, seen, depth + 1);
        String path = prefix.isEmpty() ? name : prefix + "/" + name;
        boolean dir = (attr & ATTR_DIR) != 0;
        out.add(new Entry(path, name, dir, base + sector * SECTOR, size));
        if (right != 0) walk(t, right * 4, prefix, out, seen, depth + 1);
    }

    private static boolean startsWith(byte[] b, int at, byte[] m) {
        if (at + m.length > b.length) return false;
        for (int i = 0; i < m.length; i++) if (b[at + i] != m[i]) return false;
        return true;
    }

    static int u16(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8;
    }

    static long u32(byte[] b, int o) {
        return ((long) (b[o] & 0xFF)) | ((long) (b[o + 1] & 0xFF) << 8)
                | ((long) (b[o + 2] & 0xFF) << 16) | ((long) (b[o + 3] & 0xFF) << 24);
    }
}
