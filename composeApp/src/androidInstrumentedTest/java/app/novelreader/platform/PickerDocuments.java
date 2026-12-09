package app.novelreader.platform;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;

/** Reports a valid .chm under a MIME type unknown to the reader. */
public class PickerDocuments extends DocumentsProvider {
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES};
    private static final String[] DOC_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE};
    private static final String TYPE = "application/x-picker-help";
    private File fixture;
    private File pdf;
    private File externalChm;

    @Override public boolean onCreate() {
        fixture = new File(getContext().getCacheDir(), "PickerSample.chm");
        try (InputStream source = getContext().getAssets().open("documents/mixed.chm")) {
            Files.copy(source, fixture.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            externalChm = new File(getContext().getCacheDir(), "external.chm");
            try (InputStream book = getContext().getAssets().open("documents/big5.chm")) {
                Files.copy(book, externalChm.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            pdf = new File(getContext().getCacheDir(), "ReadablePdf.pdf");
            if (!pdf.exists()) {
                android.graphics.pdf.PdfDocument document = new android.graphics.pdf.PdfDocument();
                try (java.io.OutputStream out = Files.newOutputStream(pdf.toPath())) {
                    android.graphics.pdf.PdfDocument.Page page = document.startPage(
                            new android.graphics.pdf.PdfDocument.PageInfo.Builder(500, 400, 1).create());
                    android.graphics.Paint paint = new android.graphics.Paint();
                    paint.setTextSize(20);
                    page.getCanvas().drawText("Readable PDF page", 20, 70, paint);
                    document.finishPage(page);
                    document.writeTo(out);
                } finally {
                    document.close();
                }
            }
            return true;
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        cursor.newRow().add(Root.COLUMN_ROOT_ID, "books").add(Root.COLUMN_DOCUMENT_ID, "books")
                .add(Root.COLUMN_TITLE, "CHM picker test").add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_IS_CHILD)
                .add(Root.COLUMN_MIME_TYPES, "*/*");
        return cursor;
    }

    @Override public Cursor queryDocument(String id, String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? DOC_COLUMNS : projection);
        addDocument(cursor, id);
        return cursor;
    }

    private void addDocument(MatrixCursor cursor, String id) {
        boolean directory = id.equals("books") || id.equals("shelf");
        File file = documentFile(id);
        String name = id.equals("books") ? "CHM picker test" : id.equals("shelf") ? "電子書" : file.getName();
        if (file == externalChm) name = "規則";
        cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, name)
                .add(Document.COLUMN_MIME_TYPE, directory ? Document.MIME_TYPE_DIR : id.equals("pdf") ? "application/pdf" : TYPE)
                .add(Document.COLUMN_FLAGS, 0).add(Document.COLUMN_SIZE, directory ? null : file.length());
    }

    @Override public boolean isChildDocument(String parent, String child) {
        return parent.equals("books") && child.equals("shelf") ||
                (parent.equals("books") || parent.equals("shelf")) && (child.equals("chm") || child.equals("pdf"));
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String order) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? DOC_COLUMNS : projection);
        if (parent.equals("books")) addDocument(cursor, "shelf");
        if (parent.equals("shelf")) {
            addDocument(cursor, "chm");
            addDocument(cursor, "pdf");
        }
        return cursor;
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        return ParcelFileDescriptor.open(documentFile(id), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private File documentFile(String id) {
        if (id.endsWith(".ChM")) return externalChm;
        return id.equals("pdf") ? pdf : fixture;
    }
}
