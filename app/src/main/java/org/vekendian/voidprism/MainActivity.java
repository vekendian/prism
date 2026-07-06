package org.vekendian.voidprism;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.View.OnClickListener;

/**
 * Entry point — lets the user choose between Virtual Space and ROOT mode.
 *
 * Virtual Space: the app runs inside a virtual space app (e.g. vmos,
 *   parallel space) alongside HCR2. Both apps' data directories are
 *   accessible within the virtual space's filesystem namespace.
 *
 * ROOT: the app runs normally but uses su to access HCR2's private
 *   data directory at /data/data/com.fingersoft.hcr2/.
 */
public class MainActivity extends Activity implements OnClickListener {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        View vsButton = findViewById(R.id.btn_virtual_space);
        View rootButton = findViewById(R.id.btn_root);
        View closeButton = findViewById(R.id.main_btn_close);

        vsButton.setOnClickListener(this);
        rootButton.setOnClickListener(this);
        closeButton.setOnClickListener(this);
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.main_btn_close) {
            // Entry screen — X just exits the app.
            finish();
        } else if (id == R.id.btn_virtual_space) {
            Intent intent = new Intent(this, VirtualSpaceActivity.class);
            startActivity(intent);
        } else if (id == R.id.btn_root) {
            Intent intent = new Intent(this, RootActivity.class);
            startActivity(intent);
        }
    }
}
