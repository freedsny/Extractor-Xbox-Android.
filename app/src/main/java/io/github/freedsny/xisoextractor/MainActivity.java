package io.github.freedsny.xisoextractor;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.EOFException;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {

    private static final int PICK_ISO = 1;
    private static final int PICK_FOLDER = 2;
    private static final String OCTET = "application/octet-stream";

    private Uri isoUri;
    private String isoName;
    private Uri treeUri;
    private String treeName;

    private TextView isoText, folderText, statusText, resultText;
    private Button pickIso, pickFolder, extract, cancel;
    private ProgressBar progress;

    private volatile boolean cancelled;
    private Thread worker;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // ------------------------------------------------------------------ pantalla

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        buildUi();
        Intent in = getIntent();
        if (in != null && Intent.ACTION_VIEW.equals(in.getAction()) && in.getData() != null) {
            setIso(in.getData());
        }
        refresh();
    }

    private void buildUi() {
        int pad = dp(20);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(16, 20, 28));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col);

        TextView title = text("Extractor de imágenes Xbox", 24, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        col.addView(space(6));
        col.addView(text("Saca los archivos de una imagen de disco de Xbox original (.iso o .xiso) "
                + "a una carpeta del celular. Sirve, por ejemplo, para Halo 2 (native port), "
                + "que pide la carpeta con default.xbe, maps y bink.", 15, Color.rgb(190, 200, 215)));

        col.addView(space(22));
        pickIso = button("1. Elegir la imagen del disco");
        pickIso.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, PICK_ISO);
        });
        col.addView(pickIso);
        isoText = text("", 14, Color.rgb(160, 200, 255));
        col.addView(isoText);

        col.addView(space(16));
        pickFolder = button("2. Elegir dónde guardar");
        pickFolder.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, PICK_FOLDER);
        });
        col.addView(pickFolder);
        folderText = text("", 14, Color.rgb(160, 200, 255));
        col.addView(folderText);

        col.addView(space(16));
        extract = button("3. Extraer");
        extract.setOnClickListener(v -> start());
        col.addView(extract);

        col.addView(space(18));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setVisibility(View.GONE);
        col.addView(progress, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14)));
        statusText = text("", 14, Color.rgb(210, 215, 225));
        col.addView(statusText);

        col.addView(space(10));
        cancel = button("Cancelar");
        cancel.setVisibility(View.GONE);
        cancel.setOnClickListener(v -> {
            cancelled = true;
            cancel.setEnabled(false);
            statusText.setText("Cancelando…");
        });
        col.addView(cancel);

        col.addView(space(10));
        resultText = text("", 15, Color.WHITE);
        col.addView(resultText);

        col.addView(space(24));
        col.addView(text("Mientras extrae, deja la app abierta: la pantalla se queda encendida sola. "
                + "Si se corta, vuelve a darle a Extraer con la misma carpeta y sigue donde iba. "
                + "Calcula unos 5 GB libres para Halo 2.", 13, Color.rgb(140, 150, 165)));

        setContentView(scroll);
    }

    private void refresh() {
        boolean busy = worker != null;
        isoText.setText(isoUri == null ? "Ninguna imagen elegida." : isoName);
        folderText.setText(treeUri == null ? "Ninguna carpeta elegida." : treeName);
        pickIso.setEnabled(!busy);
        pickFolder.setEnabled(!busy);
        extract.setEnabled(!busy && isoUri != null && treeUri != null);
        cancel.setVisibility(busy ? View.VISIBLE : View.GONE);
        progress.setVisibility(busy || progress.getProgress() > 0 ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        if (req == PICK_ISO) {
            setIso(u);
        } else if (req == PICK_FOLDER) {
            try {
                getContentResolver().takePersistableUriPermission(u,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (SecurityException ignored) {
            }
            treeUri = u;
            treeName = folderLabel(u);
        }
        resultText.setText("");
        refresh();
    }

    private void setIso(Uri u) {
        isoUri = u;
        String name = null;
        long size = -1;
        try (Cursor c = getContentResolver().query(u,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                if (!c.isNull(1)) size = c.getLong(1);
            }
        } catch (Exception ignored) {
        }
        if (name == null) name = u.getLastPathSegment();
        isoName = name + (size > 0 ? "  (" + gb(size) + ")" : "");
        isoBase = name;
    }

    private String isoBase;

    private String folderLabel(Uri tree) {
        String id = DocumentsContract.getTreeDocumentId(tree);
        int i = id.indexOf(':');
        String path = i >= 0 ? id.substring(i + 1) : id;
        String vol = i >= 0 ? id.substring(0, i) : "";
        String where = "primary".equals(vol) ? "Memoria del teléfono" : "Tarjeta / USB";
        return where + (path.isEmpty() ? "" : " › " + path.replace("/", " › "));
    }

    // ------------------------------------------------------------------ extracción

    private void start() {
        cancelled = false;
        resultText.setText("");
        resultText.setTextColor(Color.WHITE);
        progress.setProgress(0);
        statusText.setText("Leyendo la imagen…");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final Uri iso = isoUri, tree = treeUri;
        final String folder = folderNameFor(isoBase);
        worker = new Thread(() -> {
            String msg;
            boolean ok = false;
            try {
                msg = run(iso, tree, folder);
                ok = true;
            } catch (Cancelled c) {
                msg = "Cancelado. Lo que ya se copió se queda; dale a Extraer otra vez para seguir.";
            } catch (Throwable t) {
                msg = "No se pudo terminar: " + explain(t);
            }
            final String m = msg;
            final boolean good = ok;
            ui.post(() -> onWorkDone(m, good));
        }, "extraer");
        worker.start();
        refresh();
    }

    private void onWorkDone(String msg, boolean ok) {
        worker = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        cancel.setEnabled(true);
        resultText.setText(msg);
        resultText.setTextColor(ok ? Color.rgb(140, 230, 150) : Color.rgb(255, 140, 130));
        if (!ok) statusText.setText("");
        refresh();
    }

    private static final class Cancelled extends Exception {
    }

    private String run(Uri iso, Uri tree, String folderName) throws Exception {
        ContentResolver cr = getContentResolver();
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(iso, "r")) {
            if (pfd == null) throw new IOException("no se pudo abrir la imagen");
            FileInputStream fis = new FileInputStream(pfd.getFileDescriptor());
            final FileChannel in = fis.getChannel();
            final long total = pfd.getStatSize() > 0 ? pfd.getStatSize() : in.size();
            XisoReader.Source src = new XisoReader.Source() {
                @Override
                public void readFully(long pos, byte[] buf, int off, int len) throws IOException {
                    ByteBuffer bb = ByteBuffer.wrap(buf, off, len);
                    readAt(in, bb, pos);
                }

                @Override
                public long size() {
                    return total;
                }
            };
            XisoReader reader = XisoReader.open(src);
            List<XisoReader.Entry> entries = reader.list();

            long bytes = 0;
            int files = 0;
            boolean hasXbe = false, hasMaps = false;
            for (XisoReader.Entry e : entries) {
                if (skip(e)) continue;
                if (!e.directory) {
                    bytes += e.size;
                    files++;
                }
                if (e.path.equalsIgnoreCase("default.xbe")) hasXbe = true;
                if (e.directory && e.path.equalsIgnoreCase("maps")) hasMaps = true;
            }
            if (files == 0) throw new IOException("la imagen no tiene archivos");
            for (XisoReader.Entry e : entries) {
                if (e.offset + e.size > total && !e.directory) {
                    throw new IOException("la imagen está incompleta (le faltan datos al final)");
                }
            }

            Docs docs = new Docs(cr, tree);
            String rootId = docs.dir(docs.treeRootId(), folderName);
            Map<String, String> dirIds = new HashMap<>();
            dirIds.put("", rootId);

            ByteBuffer buf = ByteBuffer.allocateDirect(4 << 20);
            long done = 0;
            int copied = 0, skipped = 0;
            long lastUi = 0;
            for (XisoReader.Entry e : entries) {
                if (cancelled) throw new Cancelled();
                if (skip(e)) continue;
                String parentId = dirIds.get(e.parent());
                if (parentId == null) continue;      // dentro de una carpeta que se saltó
                if (e.directory) {
                    dirIds.put(e.path, docs.dir(parentId, e.name));
                    continue;
                }
                Docs.Child have = docs.child(parentId, e.name);
                if (have != null && !have.dir && have.size == e.size) {
                    done += e.size;
                    skipped++;
                    continue;                          // ya estaba completo
                }
                if (have != null) docs.delete(have.id);
                Uri out = docs.createFile(parentId, e.name);
                try (ParcelFileDescriptor op = cr.openFileDescriptor(out, "w")) {
                    if (op == null) throw new IOException("no se pudo crear " + e.path);
                    FileChannel oc = new FileOutputStream(op.getFileDescriptor()).getChannel();
                    long pos = e.offset, left = e.size;
                    while (left > 0) {
                        if (cancelled) throw new Cancelled();
                        buf.clear();
                        if (left < buf.capacity()) buf.limit((int) left);
                        readAt(in, buf, pos);
                        buf.flip();
                        while (buf.hasRemaining()) oc.write(buf);
                        int n = buf.limit();
                        pos += n;
                        left -= n;
                        done += n;
                        long now = SystemClock.uptimeMillis();
                        if (now - lastUi > 250) {
                            lastUi = now;
                            post(e.path, done, bytes);
                        }
                    }
                    try { oc.force(false); } catch (IOException ignored) { }
                }
                copied++;
            }
            post("", bytes, bytes);

            StringBuilder sb = new StringBuilder();
            sb.append("¡Listo! ").append(copied).append(copied == 1 ? " archivo copiado" : " archivos copiados");
            if (skipped > 0) sb.append(" (").append(skipped).append(" ya estaban)");
            sb.append(", ").append(gb(bytes)).append(" en total.\n\nCarpeta: «").append(folderName)
                    .append("» dentro de ").append(treeName).append(".");
            if (hasXbe && hasMaps) {
                sb.append("\n\nPara Halo 2 (native port): abre la app, toca «Choose game folder» "
                        + "y elige la carpeta «").append(folderName).append("».");
            }
            return sb.toString();
        }
    }

    /** La carpeta de actualización del sistema de Xbox no le sirve a ningún port. */
    private static boolean skip(XisoReader.Entry e) {
        String top = e.path.contains("/") ? e.path.substring(0, e.path.indexOf('/')) : e.path;
        return top.equalsIgnoreCase("$SystemUpdate");
    }

    private void post(String file, long done, long total) {
        final int p = total > 0 ? (int) (done * 1000 / total) : 1000;
        final String s = (file.isEmpty() ? "Terminando" : "Copiando " + file) + "\n"
                + gb(done) + " de " + gb(total) + "  (" + (p / 10) + " %)";
        ui.post(() -> {
            progress.setProgress(p);
            statusText.setText(s);
        });
    }

    private static void readAt(FileChannel ch, ByteBuffer bb, long pos) throws IOException {
        long p = pos;
        while (bb.hasRemaining()) {
            int n = ch.read(bb, p);
            if (n < 0) throw new EOFException("la imagen terminó antes de tiempo");
            p += n;
        }
    }

    private static String folderNameFor(String iso) {
        String n = iso == null ? "Xbox" : iso;
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        n = n.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (n.isEmpty()) n = "Xbox";
        if (n.length() > 100) n = n.substring(0, 100).trim();
        return n;
    }

    private static String explain(Throwable t) {
        String m = t.getMessage();
        if (m != null && (m.contains("ENOSPC") || m.toLowerCase(Locale.ROOT).contains("no space"))) {
            return "no hay espacio suficiente en el celular. Libera espacio y dale a Extraer otra vez: "
                    + "sigue donde iba.";
        }
        if (t instanceof SecurityException) {
            return "Android no dio permiso para esa carpeta. Elige otra (por ejemplo, una carpeta nueva en Descargas).";
        }
        return m == null ? t.getClass().getSimpleName() : m;
    }

    private static String gb(long b) {
        if (b >= 1L << 30) return String.format(Locale.US, "%.2f GB", b / (double) (1L << 30));
        if (b >= 1L << 20) return String.format(Locale.US, "%.1f MB", b / (double) (1L << 20));
        return String.format(Locale.US, "%.0f KB", b / 1024.0);
    }

    // ------------------------------------------------------------------ vistas

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    private View space(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h)));
        return v;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ carpetas (SAF)

    /** Crea carpetas y archivos dentro de la carpeta elegida, recordando lo que ya hay. */
    private static final class Docs {
        static final class Child {
            final String id;
            final boolean dir;
            final long size;

            Child(String id, boolean dir, long size) {
                this.id = id;
                this.dir = dir;
                this.size = size;
            }
        }

        private final ContentResolver cr;
        private final Uri tree;
        private final Map<String, Map<String, Child>> cache = new HashMap<>();

        Docs(ContentResolver cr, Uri tree) {
            this.cr = cr;
            this.tree = tree;
        }

        String treeRootId() {
            return DocumentsContract.getTreeDocumentId(tree);
        }

        Child child(String parentId, String name) {
            return children(parentId).get(name.toLowerCase(Locale.ROOT));
        }

        private Map<String, Child> children(String parentId) {
            Map<String, Child> m = cache.get(parentId);
            if (m != null) return m;
            m = new HashMap<>();
            Uri q = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
            try (Cursor c = cr.query(q, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    boolean dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2));
                    long size = c.isNull(3) ? -1 : c.getLong(3);
                    m.put(c.getString(1).toLowerCase(Locale.ROOT), new Child(c.getString(0), dir, size));
                }
            }
            cache.put(parentId, m);
            return m;
        }

        /** Devuelve la carpeta con ese nombre, creándola si no existe. */
        String dir(String parentId, String name) throws IOException {
            Child c = child(parentId, name);
            if (c != null && c.dir) return c.id;
            if (c != null) delete(c.id);
            Uri u = create(parentId, DocumentsContract.Document.MIME_TYPE_DIR, name);
            String id = DocumentsContract.getDocumentId(u);
            children(parentId).put(name.toLowerCase(Locale.ROOT), new Child(id, true, 0));
            cache.put(id, new HashMap<>());
            return id;
        }

        Uri createFile(String parentId, String name) throws IOException {
            Uri u = create(parentId, OCTET, name);
            children(parentId).put(name.toLowerCase(Locale.ROOT),
                    new Child(DocumentsContract.getDocumentId(u), false, -1));
            return u;
        }

        void delete(String id) throws IOException {
            try {
                DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, id));
            } catch (Exception e) {
                throw new IOException("no se pudo reemplazar un archivo viejo: " + e.getMessage());
            }
            for (Map<String, Child> m : cache.values()) {
                m.values().removeIf(ch -> ch.id.equals(id));
            }
        }

        private Uri create(String parentId, String mime, String name) throws IOException {
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId);
            Uri u;
            try {
                u = DocumentsContract.createDocument(cr, parent, mime, name);
            } catch (Exception e) {
                throw new IOException("no se pudo crear «" + name + "»: " + e.getMessage());
            }
            if (u == null) throw new IOException("no se pudo crear «" + name + "»");
            return u;
        }
    }
}
