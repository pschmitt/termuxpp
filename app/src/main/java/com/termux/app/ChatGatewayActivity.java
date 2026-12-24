package com.termux.app;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.termux.R;
import com.termux.app.chat.ChatClient;
import com.termux.app.chat.ChatGateway;

/**
 * Only a dialog: asks before it pairs the Chat View with the page whose link ({@code termuxpp://pair?url=…&code=…})
 * was opened, and without a link shows how the connection is and ends it.
 */
public class ChatGatewayActivity extends AppCompatActivity {
    @Nullable private AlertDialog dialog;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        show(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        show(intent);
    }

    @Override
    protected void onDestroy() {
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }

    private void show(@NonNull Intent intent) {
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            dialog.dismiss();
        }
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
        Uri link = intent.getData();
        String address = ChatGateway.get().address();
        if (link != null) ask(builder, link);
        else if (address != null) {
            builder.setTitle(address)
                .setMessage(ChatGateway.get().status())
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(R.string.chat_gateway_disconnect, (d, which) -> ChatGateway.get().unpair());
        } else {
            builder.setTitle(R.string.chat_gateway_title)
                .setMessage(R.string.chat_gateway_none)
                .setPositiveButton(android.R.string.ok, null);
        }
        dialog = builder.create();
        dialog.setOnDismissListener(d -> finish());
        dialog.show();
    }

    private void ask(@NonNull MaterialAlertDialogBuilder builder, @NonNull Uri link) {
        String url = link.isHierarchical() ? ChatGateway.checkedUrl(link.getQueryParameter("url")) : null;
        String code = link.isHierarchical() ? link.getQueryParameter("code") : null;
        if (url == null || code == null || code.isEmpty()) {
            builder.setMessage(R.string.chat_gateway_bad_link).setPositiveButton(android.R.string.ok, null);
            return;
        }
        String host = Uri.parse(url).getAuthority();
        builder.setTitle(getString(R.string.chat_gateway_ask_title, host))
            .setMessage(R.string.chat_gateway_ask)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.chat_gateway_connect, (d, which) -> {
                Toast.makeText(getApplicationContext(), R.string.chat_gateway_connecting, Toast.LENGTH_SHORT).show();
                ChatGateway.get().pair(url, code, new ChatClient.Callback<Void>() {
                    @Override
                    public void onSuccess(Void result) {
                        say(getApplicationContext().getString(R.string.chat_gateway_connected, host));
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        say(getApplicationContext().getString(R.string.chat_gateway_failed, message));
                    }
                });
            });
    }

    private void say(@NonNull String text) {
        Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show();
    }
}
