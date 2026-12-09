package app.novelreader.platform;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;

/** Test APK owns the document and gives the selected reader a temporary read grant. */
public class ExternalChmSender extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) return;
        Uri uri = DocumentsContract.buildDocumentUri("app.novelreader.test.picker",
                "primary:Download/電子書/規則.2.34.ChM");
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/x-picker-help")
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(view, "選擇閱讀器"));
        finish();
    }
}
