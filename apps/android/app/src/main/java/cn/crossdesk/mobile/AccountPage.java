package cn.crossdesk.mobile;

import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import static cn.crossdesk.mobile.MobileUi.*;

/** Sign in, register or sign out of the self-hosted CrossDesk account service. */
final class AccountPage {
    private final MainActivity activity;
    private final MobileUi ui;
    private final Runnable back;
    private final AccountApi account;
    private final Runnable changed;
    private boolean registering;
    private TextView error, submit;
    private EditText user, password;

    AccountPage(MainActivity activity, MobileUi ui, Runnable back, AccountApi account, Runnable changed) {
        this.activity = activity; this.ui = ui; this.back = back; this.account = account; this.changed = changed;
    }

    void show() {
        boolean signedIn = account != null && account.signedIn();
        LinearLayout content = activity.formPage("account", L10n.tr(signedIn ? "我的账号" : "登录 CrossDesk"), back);
        if (signedIn) signedIn(content); else form(content);
    }

    private void form(LinearLayout content) {
        LinearLayout card = activity.section(content, "");
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(18));
        card.addView(body);

        body.addView(new SegmentedControl(ui, new String[]{L10n.tr("登录"), L10n.tr("注册")},
                registering ? 1 : 0, true, index -> { registering = index == 1; show(); }),
                ui.size(-1, MobileUi.SEGMENT_HEIGHT));
        ui.gap(body, 16);

        user = input(L10n.tr("用户名"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        body.addView(user, ui.size(-1, MobileUi.FIELD));
        ui.gap(body, 10);
        password = input(L10n.tr("密码"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setTransformationMethod(new PasswordTransformationMethod());
        body.addView(password, ui.size(-1, MobileUi.FIELD));

        ui.gap(body, 8);
        error = ui.detail("");
        error.setTextColor(RED);
        error.setMinHeight(ui.dp(18));
        body.addView(error);
        ui.gap(body, 8);

        submit = ui.primary(L10n.tr(registering ? "创建账号" : "登录"), this::submit);
        body.addView(submit, ui.size(-1, MobileUi.BUTTON));
        ui.gap(body, 4);
        if (account != null) {
            TextView address = ui.detail(account.baseUrl());
            address.setTextIsSelectable(true);
            body.addView(address);
        }

        ui.gap(content, 18);
        activity.footer(content, L10n.tr("密码不会保存在本机，登录凭据加密存放在 Android Keystore；设备列表由你自己的账号服务返回。"));
    }

    private void signedIn(LinearLayout content) {
        LinearLayout card = activity.section(content, "");
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18));
        card.addView(body);
        TextView name = ui.pageTitle(account.username());
        name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.addView(name);
        ui.gap(body, 8);
        body.addView(ui.detail(L10n.format("{0} 台设备 · {1} 台在线", account.devices().size(), account.onlineCount())));
        ui.gap(body, 18);
        TextView out = ui.action(L10n.tr("退出登录"), RED, this::signOut);
        out.setBackground(ui.outlined(SUNKEN, LINE_STRONG, MobileUi.RADIUS_CONTROL));
        body.addView(out, ui.size(-1, MobileUi.BUTTON));

        ui.gap(content, 18);
        LinearLayout server = activity.section(content, L10n.tr("账号服务"));
        TextView address = ui.detail(account.baseUrl());
        address.setTextIsSelectable(true);
        address.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(16));
        server.addView(address);

        ui.gap(content, 8);
        activity.footer(content, L10n.tr("账号凭据只发往这台账号服务；退出后本机仍保留连接记录和保存的密码。"));
    }

    private EditText input(String hint, int type) {
        EditText field = new EditText(ui.context);
        field.setHint(hint);
        field.setContentDescription(hint);
        field.setInputType(type);
        field.setSingleLine(true);
        field.setTextSize(16);
        field.setTextColor(INK);
        field.setHintTextColor(TERTIARY);
        field.setPadding(ui.dp(14), 0, ui.dp(14), 0);
        field.setBackground(ui.background(BACKGROUND, MobileUi.RADIUS_TILE));
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return field;
    }

    private void submit() {
        String name = user.getText().toString().trim();
        String secret = password.getText().toString();
        if (name.isEmpty()) { error.setText(L10n.tr("请输入用户名")); return; }
        if (secret.length() < 6) { error.setText(L10n.tr("密码至少 6 位")); return; }
        error.setText("");
        submit.setEnabled(false);
        submit.setAlpha(.5f);
        AccountApi.Callback done = (ok, code) -> {
            submit.setEnabled(true);
            submit.setAlpha(1f);
            if (!ok) { error.setText(message(code)); return; }
            activity.toast(registering ? L10n.tr("账号已创建") : L10n.tr("已登录"));
            changed.run();
        };
        if (registering) account.register(name, secret, done);
        else account.login(name, secret, done);
    }

    private void signOut() {
        new android.app.AlertDialog.Builder(activity)
                .setTitle(L10n.tr("退出登录？"))
                .setMessage(L10n.tr("退出后本机不再显示账号下的设备，连接记录和保存的密码仍保留在本机。"))
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("退出登录"), (dialog, which) -> account.logout((ok, code) -> {
                    activity.toast(L10n.tr("已退出登录"));
                    changed.run();
                })).show();
    }

    private String message(String code) {
        if ("invalid_credentials".equals(code)) return L10n.tr("用户名或密码错误");
        if ("username_taken".equals(code)) return L10n.tr("这个用户名已被占用");
        if ("invalid_request".equals(code) || "weak_password".equals(code)) return L10n.tr("用户名或密码不符合要求");
        if ("tls".equals(code)) return L10n.tr("账号服务证书校验失败");
        if ("network".equals(code)) return L10n.tr("无法连接账号服务，请检查网络");
        return L10n.tr("操作失败，请稍后重试");
    }
}
