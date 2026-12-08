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

    @Override public boolean onCreate() {
        fixture = new File(getContext().getCacheDir(), "PickerSample.chm");
        try (InputStream source = getContext().getAssets().open("documents/mixed.chm")) {
            Files.copy(source, fixture.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        cursor.newRow().add(Root.COLUMN_ROOT_ID, "books").add(Root.COLUMN_DOCUMENT_ID, "books")
                .add(Root.COLUMN_TITLE, "CHM picker test").add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_MIME_TYPES, "*/*");
        return cursor;
    }

    @Override public Cursor queryDocument(String id, String[] projection) {
        boolean root = id.equals("books");
        MatrixCursor cursor = new MatrixCursor(projection == null ? DOC_COLUMNS : projection);
        cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id)
                .add(Document.COLUMN_DISPLAY_NAME, root ? "CHM picker test" : fixture.getName())
                .add(Document.COLUMN_MIME_TYPE, root ? Document.MIME_TYPE_DIR : TYPE)
                .add(Document.COLUMN_FLAGS, 0).add(Document.COLUMN_SIZE, root ? null : fixture.length());
        return cursor;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String order) {
        return queryDocument("chm", projection);
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        return ParcelFileDescriptor.open(fixture, ParcelFileDescriptor.MODE_READ_ONLY);
    }
}
