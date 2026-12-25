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
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.EOFException;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {

    private static final int PICK_ISO = 1;
    private static final int PICK_FOLDER = 2;
    private static final String OCTET = "application/octet-stream";
    private static final int BG = Color.rgb(16, 20, 28);
    private static final int MUTED = Color.rgb(190, 200, 215);
    private static final int ACCENT = Color.rgb(160, 200, 255);

    private Uri isoUri;
    private String isoName, isoBase;
    private Uri treeUri;
    private String treeName;

    // pantalla principal
    private View mainView;
    private TextView isoText, folderText, statusText, resultText;
    private Button pickIso, pickFolder, extractAll, browse, cancel;
    private ProgressBar progress;

    // explorador
    private View browserView;
    private TextView pathText, selectionText, browserStatus;
    private ListView list;
    private Button exportSel, selectAll;
    private final RowAdapter adapter = new RowAdapter();
    private boolean inBrowser;

    // contenido de la imagen abierta en el explorador
    private Uri listedIso;
    private final Map<String, List<XisoReader.Entry>> children = new HashMap<>();
    private final Map<String, Long> folderBytes = new HashMap<>();
    private final Map<String, List<String>> folderFiles = new HashMap<>();
    private final Map<String, Long> fileSize = new HashMap<>();
    private final Set<String> selected = new HashSet<>();
    private String currentDir = "";

    private boolean pendingExport;          // exportar apenas se elija la carpeta
    private volatile boolean cancelled;
    private Thread worker;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // ================================================================== inicio

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        mainView = buildMain();
        browserView = buildBrowser();
        showMain();
        Intent in = getIntent();
        if (in != null && Intent.ACTION_VIEW.equals(in.getAction()) && in.getData() != null) {
            setIso(in.getData());
        }
        refresh();
    }

    private void showMain() {
        inBrowser = false;
        setContentView(mainView);
        refresh();
    }

    private void showBrowser() {
        inBrowser = true;
        setContentView(browserView);
        refreshBrowser();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (inBrowser) {
            if (!currentDir.isEmpty()) {
                openDir(parentOf(currentDir));
            } else {
                showMain();
            }
            return;
        }
        super.onBackPressed();
    }

    // ================================================================== pantalla principal

    private View buildMain() {
        int pad = dp(20);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col);

        TextView title = text("Extractor de imágenes Xbox", 24, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        col.addView(space(6));
        col.addView(text("Abre una imagen de disco de Xbox original (.iso o .xiso) para sacar todos sus "
                + "archivos o solo los que elijas. Sirve, por ejemplo, para Halo 2 (native port), "
                + "que pide la carpeta con default.xbe, maps y bink.", 15, MUTED));

        col.addView(space(22));
        pickIso = button("1. Elegir la imagen del disco");
        pickIso.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, PICK_ISO);
        });
        col.addView(pickIso);
        isoText = text("", 14, ACCENT);
        col.addView(isoText);

        col.addView(space(16));
        pickFolder = button("2. Elegir dónde guardar");
        pickFolder.setOnClickListener(v -> pickFolder());
        col.addView(pickFolder);
        folderText = text("", 14, ACCENT);
        col.addView(folderText);

        col.addView(space(22));
        col.addView(text("3. ¿Qué quieres hacer?", 15, Color.WHITE));
        col.addView(space(6));
        extractAll = button("Extraer todo");
        extractAll.setOnClickListener(v -> startExport(null));
        col.addView(extractAll);
        col.addView(text("Saca todos los archivos de la imagen, con sus carpetas.", 13, MUTED));
        col.addView(space(10));
        browse = button("Ver archivos y elegir");
        browse.setOnClickListener(v -> openBrowser());
        col.addView(browse);
        col.addView(text("Mira todo lo que trae la imagen y exporta solo lo que marques.", 13, MUTED));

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
        col.addView(text("Mientras copia, deja la app abierta: la pantalla se queda encendida sola. "
                + "Si se corta, repite lo mismo con la misma carpeta y sigue donde iba. "
                + "Calcula unos 5 GB libres para Halo 2.", 13, Color.rgb(140, 150, 165)));
        return scroll;
    }

    private void refresh() {
        boolean busy = worker != null;
        isoText.setText(isoUri == null ? "Ninguna imagen elegida." : isoName);
        folderText.setText(treeUri == null ? "Ninguna carpeta elegida." : treeName);
        pickIso.setEnabled(!busy);
        pickFolder.setEnabled(!busy);
        extractAll.setEnabled(!busy && isoUri != null && treeUri != null);
        browse.setEnabled(!busy && isoUri != null);
        cancel.setVisibility(busy ? View.VISIBLE : View.GONE);
        progress.setVisibility(busy || progress.getProgress() > 0 ? View.VISIBLE : View.GONE);
    }

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(i, PICK_FOLDER);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) {
            pendingExport = false;
            return;
        }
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
            if (pendingExport) {
                pendingExport = false;
                exportSelection();
                return;
            }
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

    private String folderLabel(Uri tree) {
        String id = DocumentsContract.getTreeDocumentId(tree);
        int i = id.indexOf(':');
        String path = i >= 0 ? id.substring(i + 1) : id;
        String vol = i >= 0 ? id.substring(0, i) : "";
        String where = "primary".equals(vol) ? "Memoria del teléfono" : "Tarjeta / USB";
        return where + (path.isEmpty() ? "" : " › " + path.replace("/", " › "));
    }

    // ================================================================== explorador

    private View buildBrowser() {
        int pad = dp(14);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(BG);
        col.setPadding(pad, pad, pad, pad);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("‹ Atrás");
        back.setOnClickListener(v -> onBackPressed());
        top.addView(back);
        pathText = text("", 16, Color.WHITE);
        pathText.setTypeface(Typeface.DEFAULT_BOLD);
        pathText.setPadding(dp(10), 0, 0, 0);
        pathText.setSingleLine(true);
        pathText.setEllipsize(TextUtils.TruncateAt.START);
        top.addView(pathText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(top);

        browserStatus = text("", 14, MUTED);
        col.addView(browserStatus);

        list = new ListView(this);
        list.setAdapter(adapter);
        list.setDividerHeight(dp(1));
        list.setOnItemClickListener((p, v, pos, id) -> {
            XisoReader.Entry e = adapter.getItem(pos);
            if (e.directory) openDir(e.path);
            else toggleFile(e.path);
        });
        col.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        selectionText = text("", 14, Color.WHITE);
        selectionText.setPadding(0, dp(8), 0, dp(6));
        col.addView(selectionText);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        selectAll = button("Marcar todo aquí");
        selectAll.setOnClickListener(v -> toggleFolder(currentDir));
        bottom.addView(selectAll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        exportSel = button("Exportar");
        exportSel.setOnClickListener(v -> exportSelection());
        bottom.addView(exportSel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(bottom);
        return col;
    }

    private void openBrowser() {
        if (isoUri == null) return;
        if (isoUri.equals(listedIso) && !children.isEmpty()) {
            showBrowser();
            return;
        }
        children.clear();
        folderBytes.clear();
        folderFiles.clear();
        fileSize.clear();
        selected.clear();
        currentDir = "";
        listedIso = null;
        showBrowser();
        browserStatus.setText("Leyendo la imagen…");
        final Uri iso = isoUri;
        new Thread(() -> {
            List<XisoReader.Entry> entries = null;
            String err = null;
            try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(iso, "r")) {
                if (pfd == null) throw new IOException("no se pudo abrir la imagen");
                FileChannel in = new FileInputStream(pfd.getFileDescriptor()).getChannel();
                entries = XisoReader.open(source(in, pfd)).list();
            } catch (Throwable t) {
                err = explain(t);
            }
            final List<XisoReader.Entry> got = entries;
            final String e = err;
            ui.post(() -> {
                if (got == null) {
                    browserStatus.setText("No se pudo leer: " + e);
                    return;
                }
                index(got);
                listedIso = iso;
                openDir("");
            });
        }, "leer").start();
    }

    /** Arma el árbol: hijos por carpeta, tamaños y archivos de cada carpeta. */
    private void index(List<XisoReader.Entry> entries) {
        for (XisoReader.Entry e : entries) {
            List<XisoReader.Entry> l = children.get(e.parent());
            if (l == null) children.put(e.parent(), l = new ArrayList<>());
            l.add(e);
            if (!e.directory) {
                fileSize.put(e.path, e.size);
                String p = e.parent();
                while (true) {
                    Long b = folderBytes.get(p);
                    folderBytes.put(p, (b == null ? 0 : b) + e.size);
                    List<String> f = folderFiles.get(p);
                    if (f == null) folderFiles.put(p, f = new ArrayList<>());
                    f.add(e.path);
                    if (p.isEmpty()) break;
                    p = parentOf(p);
                }
            }
        }
        for (List<XisoReader.Entry> l : children.values()) {
            Collections.sort(l, (a, b) -> {
                if (a.directory != b.directory) return a.directory ? -1 : 1;
                return a.name.compareToIgnoreCase(b.name);
            });
        }
    }

    private void openDir(String dir) {
        currentDir = dir;
        List<XisoReader.Entry> l = children.get(dir);
        adapter.set(l == null ? new ArrayList<>() : l);
        list.setSelection(0);
        refreshBrowser();
    }

    private void toggleFile(String path) {
        if (!selected.remove(path)) selected.add(path);
        adapter.notifyDataSetChanged();
        refreshBrowser();
    }

    /** Marca toda la carpeta, o la desmarca si ya estaba toda marcada. */
    private void toggleFolder(String dir) {
        List<String> files = folderFiles.get(dir);
        if (files == null || files.isEmpty()) return;
        if (selected.containsAll(files)) selected.removeAll(files);
        else selected.addAll(files);
        adapter.notifyDataSetChanged();
        refreshBrowser();
    }

    private void refreshBrowser() {
        if (listedIso == null) {
            pathText.setText(isoBase == null ? "Imagen" : isoBase);
            selectionText.setText("");
            exportSel.setEnabled(false);
            selectAll.setEnabled(false);
            return;
        }
        pathText.setText(currentDir.isEmpty() ? "Disco" : "Disco › " + currentDir.replace("/", " › "));
        List<XisoReader.Entry> l = children.get(currentDir);
        int n = l == null ? 0 : l.size();
        Long here = folderBytes.get(currentDir);
        browserStatus.setText(n == 0 ? "Carpeta vacía."
                : n + (n == 1 ? " elemento" : " elementos") + " · " + gb(here == null ? 0 : here)
                + "  —  Toca una carpeta para entrar, o su casilla para marcarla entera.");
        long bytes = 0;
        for (String p : selected) bytes += fileSize.get(p);
        selectionText.setText(selected.isEmpty() ? "Nada marcado."
                : "Marcados: " + selected.size() + (selected.size() == 1 ? " archivo" : " archivos")
                + " · " + gb(bytes));
        exportSel.setEnabled(!selected.isEmpty() && worker == null);
        List<String> f = folderFiles.get(currentDir);
        boolean all = f != null && !f.isEmpty() && selected.containsAll(f);
        selectAll.setText(all ? "Desmarcar todo aquí" : "Marcar todo aquí");
        selectAll.setEnabled(f != null && !f.isEmpty());
    }

    private void exportSelection() {
        if (selected.isEmpty()) return;
        if (treeUri == null) {
            pendingExport = true;
            pickFolder();
            return;
        }
        showMain();
        startExport(new HashSet<>(selected));
    }

    private final class RowAdapter extends BaseAdapter {
        private List<XisoReader.Entry> items = new ArrayList<>();

        void set(List<XisoReader.Entry> l) {
            items = l;
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public XisoReader.Entry getItem(int i) {
            return items.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            Row row = old instanceof Row ? (Row) old : new Row();
            row.bind(items.get(i));
            return row;
        }
    }

    private final class Row extends LinearLayout {
        final CheckBox box;
        final TextView name, info;
        XisoReader.Entry entry;

        Row() {
            super(MainActivity.this);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(0, dp(6), dp(6), dp(6));
            setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
            box = new CheckBox(MainActivity.this);
            box.setFocusable(false);
            box.setOnClickListener(v -> {
                if (entry == null) return;
                if (entry.directory) toggleFolder(entry.path);
                else toggleFile(entry.path);
            });
            addView(box);
            LinearLayout texts = new LinearLayout(MainActivity.this);
            texts.setOrientation(VERTICAL);
            name = text("", 16, Color.WHITE);
            info = text("", 12, MUTED);
            texts.addView(name);
            texts.addView(info);
            addView(texts, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        void bind(XisoReader.Entry e) {
            entry = e;
            if (e.directory) {
                List<String> f = folderFiles.get(e.path);
                int total = f == null ? 0 : f.size();
                int marked = 0;
                if (f != null) for (String p : f) if (selected.contains(p)) marked++;
                box.setChecked(total > 0 && marked == total);
                box.setEnabled(total > 0);
                Long b = folderBytes.get(e.path);
                name.setText("📁  " + e.name);
                String s = total + (total == 1 ? " archivo" : " archivos") + " · " + gb(b == null ? 0 : b);
                if (marked > 0 && marked < total) s += " · " + marked + " marcados";
                info.setText(s + "   ›");
            } else {
                box.setEnabled(true);
                box.setChecked(selected.contains(e.path));
                name.setText("📄  " + e.name);
                info.setText(gb(e.size));
            }
        }
    }

    // ================================================================== extracción

    /** onlyFiles == null: todo (menos $SystemUpdate). Si no, solo esos archivos. */
    private void startExport(final Set<String> onlyFiles) {
        if (isoUri == null || treeUri == null || worker != null) return;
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
                msg = run(iso, tree, folder, onlyFiles);
                ok = true;
            } catch (Cancelled c) {
                msg = "Cancelado. Lo que ya se copió se queda; repítelo para seguir donde iba.";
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

    private XisoReader.Source source(final FileChannel in, ParcelFileDescriptor pfd) throws IOException {
        final long total = pfd.getStatSize() > 0 ? pfd.getStatSize() : in.size();
        return new XisoReader.Source() {
            @Override
            public void readFully(long pos, byte[] buf, int off, int len) throws IOException {
                readAt(in, ByteBuffer.wrap(buf, off, len), pos);
            }

            @Override
            public long size() {
                return total;
            }
        };
    }

    private String run(Uri iso, Uri tree, String folderName, Set<String> onlyFiles) throws Exception {
        ContentResolver cr = getContentResolver();
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(iso, "r")) {
            if (pfd == null) throw new IOException("no se pudo abrir la imagen");
            final FileChannel in = new FileInputStream(pfd.getFileDescriptor()).getChannel();
            XisoReader.Source src = source(in, pfd);
            long total = src.size();
            List<XisoReader.Entry> entries = XisoReader.open(src).list();

            long bytes = 0;
            int files = 0;
            boolean hasXbe = false, hasMaps = false;
            for (XisoReader.Entry e : entries) {
                if (!wanted(e, onlyFiles)) continue;
                if (!e.directory) {
                    if (e.offset + e.size > total) {
                        throw new IOException("la imagen está incompleta (le faltan datos al final)");
                    }
                    bytes += e.size;
                    files++;
                    if (e.path.equalsIgnoreCase("default.xbe")) hasXbe = true;
                    if (e.path.toLowerCase(Locale.ROOT).startsWith("maps/")) hasMaps = true;
                }
            }
            if (files == 0) throw new IOException("no hay archivos para copiar");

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
                if (!wanted(e, onlyFiles)) continue;
                if (e.directory) {
                    ensureDir(docs, dirIds, e.path);
                    continue;
                }
                String parentId = ensureDir(docs, dirIds, e.parent());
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
                    try {
                        oc.force(false);
                    } catch (IOException ignored) {
                    }
                }
                copied++;
            }
            post("", bytes, bytes);

            StringBuilder sb = new StringBuilder();
            sb.append("¡Listo! ").append(copied).append(copied == 1 ? " archivo copiado" : " archivos copiados");
            if (skipped > 0) sb.append(" (").append(skipped).append(" ya estaban)");
            sb.append(", ").append(gb(bytes)).append(" en total.\n\nCarpeta: «").append(folderName)
                    .append("» dentro de ").append(treeName).append(".");
            if (onlyFiles != null) {
                sb.append("\nSe guardaron con las mismas carpetas que tienen en el disco.");
            }
            if (onlyFiles == null && hasXbe && hasMaps) {
                sb.append("\n\nPara Halo 2 (native port): abre la app, toca «Choose game folder» "
                        + "y elige la carpeta «").append(folderName).append("».");
            }
            return sb.toString();
        }
    }

    private static boolean wanted(XisoReader.Entry e, Set<String> onlyFiles) {
        if (onlyFiles != null) return !e.directory && onlyFiles.contains(e.path);
        // La actualización del sistema de la Xbox no le sirve a ningún port.
        String top = e.path.contains("/") ? e.path.substring(0, e.path.indexOf('/')) : e.path;
        return !top.equalsIgnoreCase("$SystemUpdate");
    }

    /** Crea (o encuentra) la carpeta y todas las de arriba. */
    private static String ensureDir(Docs docs, Map<String, String> ids, String path) throws IOException {
        String id = ids.get(path);
        if (id != null) return id;
        String parentId = ensureDir(docs, ids, parentOf(path));
        String name = path.substring(path.lastIndexOf('/') + 1);
        id = docs.dir(parentId, name);
        ids.put(path, id);
        return id;
    }

    private static String parentOf(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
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
            return "no hay espacio suficiente en el celular. Libera espacio y repítelo: sigue donde iba.";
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

    // ================================================================== vistas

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

    // ================================================================== carpetas (SAF)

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
