package com.agy.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.agy.proxy.BypassProxyServer;
import com.agy.proxy.PaidGatewayClient;
import com.agy.shell.RootDetector;
import com.agy.shell.ShizukuBridge;

/**
 * Settings activity to view device bot command, update proxy credentials,
 * detect Root access, and manage Shizuku permissions.
 */
public class ProxySettingsActivity extends Activity {

    private static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";
    private static final String SHIZUKU_PERM = "moe.shizuku.manager.permission.API_V23";
    private static final int REQ_SHIZUKU = 2001;

    private TextView tvProxyStatus;
    private TextView tvPaidStatus;
    private TextView tvShizukuStatus;
    private TextView tvRootStatus;
    private EditText etProxyKey;
    private EditText etPaidPin;
    private LinearLayout paidPinContainer;
    private Switch swBypass;
    private Switch swPaid;
    private boolean updatingSwitches = false;
    private volatile boolean awaitingPaidStorefrontReturn = false;
    private ShizukuBridge shizukuBridge;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Настройки Antigravity");

        shizukuBridge = new ShizukuBridge(this);

        ScrollView scrollView = new ScrollView(this);
        scrollView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView.setBackgroundColor(Color.parseColor("#121214"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        scrollView.addView(root);

        // Header Title
        TextView tvTitle = new TextView(this);
        tvTitle.setText("Настройки Antigravity");
        tvTitle.setTextSize(20);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setPadding(0, 0, 0, dp(12));
        root.addView(tvTitle);

        // --- ROOT NOTICE BANNER (if root detected) ---
        boolean isRoot = RootDetector.isRootAvailable();
        if (isRoot) {
            LinearLayout bannerRoot = new LinearLayout(this);
            bannerRoot.setOrientation(LinearLayout.VERTICAL);
            bannerRoot.setBackgroundColor(Color.parseColor("#1B2E1E"));
            bannerRoot.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lpBanner = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lpBanner.setMargins(0, 0, 0, dp(14));
            bannerRoot.setLayoutParams(lpBanner);

            TextView tvBannerTitle = new TextView(this);
            tvBannerTitle.setText("👑 Обнаружен Root-доступ");
            tvBannerTitle.setTextColor(Color.parseColor("#81C784"));
            tvBannerTitle.setTextSize(14);
            tvBannerTitle.setTypeface(null, Typeface.BOLD);
            bannerRoot.addView(tvBannerTitle);

            TextView tvBannerDesc = new TextView(this);
            tvBannerDesc.setText("На устройстве есть Root (su). Из-за наличия Root служба Shizuku не обязательна — системные команды можно выполнять напрямую. Однако использование Shizuku по-прежнему полностью разрешено и доступно ниже.");
            tvBannerDesc.setTextColor(Color.parseColor("#C8E6C9"));
            tvBannerDesc.setTextSize(12);
            tvBannerDesc.setPadding(0, dp(4), 0, dp(8));
            bannerRoot.addView(tvBannerDesc);

            Button btnTestSu = createButton("👑 Проверить Root (su -c id)");
            btnTestSu.setBackgroundColor(Color.parseColor("#2E7D32"));
            btnTestSu.setOnClickListener(v -> testSuShell());
            bannerRoot.addView(btnTestSu);

            tvRootStatus = new TextView(this);
            tvRootStatus.setTextSize(12);
            tvRootStatus.setTextColor(Color.parseColor("#A5D6A7"));
            tvRootStatus.setTypeface(Typeface.MONOSPACE);
            tvRootStatus.setPadding(0, dp(4), 0, dp(4));
            bannerRoot.addView(tvRootStatus);

            root.addView(bannerRoot);
        }

        // --- SECTION 1: PROXY & BOT COMMAND ---
        addSectionHeader(root, "1. Обход блокировок");

        // Switch toggle
        LinearLayout switchRow = new LinearLayout(this);
        switchRow.setOrientation(LinearLayout.HORIZONTAL);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        switchRow.setPadding(0, dp(4), 0, dp(10));

        TextView tvSwitchLabel = new TextView(this);
        tvSwitchLabel.setText("Обход блокировок");
        tvSwitchLabel.setTextColor(Color.WHITE);
        tvSwitchLabel.setTextSize(15);
        tvSwitchLabel.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lpLabel = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        tvSwitchLabel.setLayoutParams(lpLabel);
        switchRow.addView(tvSwitchLabel);

        swBypass = new Switch(this);
        boolean paidActiveInit = BypassProxyServer.isPaidEnabled(this);
        swBypass.setChecked(!paidActiveInit && BypassProxyServer.isProxyEnabled(this));
        swBypass.setEnabled(!paidActiveInit);
        swBypass.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitches) return;
            if (isChecked && BypassProxyServer.isPaidEnabled(this)) {
                updatingSwitches = true;
                swBypass.setChecked(false);
                swBypass.setEnabled(false);
                updatingSwitches = false;
                Toast.makeText(this, "Нельзя включить FREE при активном PAID", Toast.LENGTH_SHORT).show();
                return;
            }
            BypassProxyServer.setProxyEnabled(this, isChecked);
            updateProxyStatusUi();
            Toast.makeText(this, isChecked ? "Обход блокировок (FREE) включен" : "Обход блокировок (FREE) выключен", Toast.LENGTH_SHORT).show();
        });
        switchRow.addView(swBypass);
        root.addView(switchRow);

        final String botCmd = BypassProxyServer.getBotCommand(this);
        TextView tvCmdLabel = new TextView(this);
        tvCmdLabel.setText("Ваша команда для группы Telegram (@nova_txt):");
        tvCmdLabel.setTextColor(Color.parseColor("#AAAAAA"));
        tvCmdLabel.setTextSize(12);
        root.addView(tvCmdLabel);

        final TextView tvCmd = new TextView(this);
        tvCmd.setText(botCmd);
        tvCmd.setTextColor(Color.parseColor("#4CAF50"));
        tvCmd.setTextSize(16);
        tvCmd.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvCmd.setPadding(0, dp(2), 0, dp(4));
        tvCmd.setTextIsSelectable(true);
        root.addView(tvCmd);

        Button btnCopyCmd = createButton("📋 Скопировать команду");
        btnCopyCmd.setOnClickListener(v -> copyText(botCmd, "Команда"));
        root.addView(btnCopyCmd);

        TextView tvKeyLabel = new TextView(this);
        tvKeyLabel.setText("Ключ доступа из группы (agk1...):");
        tvKeyLabel.setTextColor(Color.parseColor("#AAAAAA"));
        tvKeyLabel.setTextSize(13);
        tvKeyLabel.setPadding(0, dp(10), 0, dp(4));
        root.addView(tvKeyLabel);

        etProxyKey = createEditText("Вставьте ключ agk1... сюда");
        root.addView(etProxyKey);

        Button btnSaveKey = createButton("💾 Сохранить и активировать ключ");
        btnSaveKey.setOnClickListener(v -> saveProxyKey());
        root.addView(btnSaveKey);

        tvProxyStatus = new TextView(this);
        tvProxyStatus.setTextSize(14);
        tvProxyStatus.setTypeface(null, Typeface.BOLD);
        tvProxyStatus.setPadding(0, dp(4), 0, dp(10));
        root.addView(tvProxyStatus);

        // --- PAID MODE CARD (dedicated EU gateways + leak protection) ---
        LinearLayout paidCard = new LinearLayout(this);
        paidCard.setOrientation(LinearLayout.VERTICAL);
        paidCard.setBackgroundColor(Color.parseColor("#182230"));
        paidCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lpPaid = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpPaid.setMargins(0, dp(4), 0, dp(14));
        paidCard.setLayoutParams(lpPaid);

        LinearLayout paidRow = new LinearLayout(this);
        paidRow.setOrientation(LinearLayout.HORIZONTAL);
        paidRow.setGravity(Gravity.CENTER_VERTICAL);
        paidRow.setPadding(0, 0, 0, dp(6));

        TextView tvPaidTitle = new TextView(this);
        tvPaidTitle.setText("💎 Режим PAID (выделенные серверы)");
        tvPaidTitle.setTextColor(Color.parseColor("#90CAF9"));
        tvPaidTitle.setTextSize(15);
        tvPaidTitle.setTypeface(null, Typeface.BOLD);
        tvPaidTitle.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        paidRow.addView(tvPaidTitle);

        swPaid = new Switch(this);
        swPaid.setChecked(BypassProxyServer.isPaidEnabled(this));
        swPaid.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingSwitches) return;
            BypassProxyServer.setPaidEnabled(this, isChecked);
            updatingSwitches = true;
            if (swBypass != null) {
                if (isChecked) {
                    swBypass.setChecked(false);
                    swBypass.setEnabled(false);
                } else {
                    swBypass.setEnabled(true);
                }
            }
            updatingSwitches = false;
            updateProxyStatusUi();
            Toast.makeText(this, isChecked ? "Режим PAID включён (FREE отключён, защита от утечек IP)" : "Режим PAID выключен", Toast.LENGTH_SHORT).show();
        });
        paidRow.addView(swPaid);
        paidCard.addView(paidRow);

        TextView tvPaidDesc = new TextView(this);
        tvPaidDesc.setText("Выделенные европейские шлюзы AI Unlocker + блокировка прямых утечек. Привяжите устройство через официальную Витрину (nova.gratis) или по 8-значному PIN-коду.");
        tvPaidDesc.setTextColor(Color.parseColor("#B0BEC5"));
        tvPaidDesc.setTextSize(12);
        tvPaidDesc.setPadding(0, 0, 0, dp(6));
        paidCard.addView(tvPaidDesc);

        TextView tvPaidDisclaimer = new TextView(this);
        tvPaidDisclaimer.setText("⚠️ Это неофициальный Android-порт — он не связан с сайтом nova.gratis. По всем вопросам и ошибкам приложения пишите в Issues на GitHub (Bananchik0901/antigravity-android) или на почту ivan.op.0901@mail.ru, а не в поддержку сайта.");
        tvPaidDisclaimer.setTextColor(Color.parseColor("#FFCC80"));
        tvPaidDisclaimer.setTextSize(11);
        tvPaidDisclaimer.setTextIsSelectable(true);
        tvPaidDisclaimer.setPadding(0, 0, 0, dp(8));
        paidCard.addView(tvPaidDisclaimer);

        TextView tvPaidDevCode = new TextView(this);
        tvPaidDevCode.setText("Код устройства: " + PaidGatewayClient.getDeviceCodeSafe(this));
        tvPaidDevCode.setTextColor(Color.parseColor("#80CBC4"));
        tvPaidDevCode.setTextSize(12);
        tvPaidDevCode.setTypeface(Typeface.MONOSPACE);
        tvPaidDevCode.setTextIsSelectable(true);
        tvPaidDevCode.setPadding(0, 0, 0, dp(6));
        paidCard.addView(tvPaidDevCode);

        Button btnOpenStorefront = createButton("🌐 Открыть Витрину (автопривязка)");
        btnOpenStorefront.setBackgroundColor(Color.parseColor("#00897B"));
        btnOpenStorefront.setOnClickListener(v -> openPaidStorefront());
        paidCard.addView(btnOpenStorefront);

        Button btnCheckPaid = createButton("🔍 Проверить статус PAID");
        btnCheckPaid.setBackgroundColor(Color.parseColor("#37474F"));
        btnCheckPaid.setOnClickListener(v -> checkPaidStatus());
        paidCard.addView(btnCheckPaid);

        Button btnToggleManualPin = createButton("🔑 Ввести PIN-код вручную (если авто не сработало)");
        btnToggleManualPin.setBackgroundColor(Color.parseColor("#263238"));
        btnToggleManualPin.setOnClickListener(v -> {
            if (paidPinContainer != null) {
                int vis = paidPinContainer.getVisibility() == android.view.View.VISIBLE
                        ? android.view.View.GONE : android.view.View.VISIBLE;
                paidPinContainer.setVisibility(vis);
            }
        });
        paidCard.addView(btnToggleManualPin);

        paidPinContainer = new LinearLayout(this);
        paidPinContainer.setOrientation(LinearLayout.VERTICAL);
        paidPinContainer.setVisibility(android.view.View.GONE);

        etPaidPin = createEditText("8-значный PIN-код (1234-5678)");
        paidPinContainer.addView(etPaidPin);

        Button btnConnectPin = createButton("🔗 Привязать по PIN-коду");
        btnConnectPin.setBackgroundColor(Color.parseColor("#1565C0"));
        btnConnectPin.setOnClickListener(v -> connectPaidPin());
        paidPinContainer.addView(btnConnectPin);

        paidCard.addView(paidPinContainer);

        tvPaidStatus = new TextView(this);
        tvPaidStatus.setTextSize(12);
        tvPaidStatus.setTextColor(Color.parseColor("#CFD8DC"));
        tvPaidStatus.setPadding(0, dp(2), 0, dp(2));
        paidCard.addView(tvPaidStatus);

        root.addView(paidCard);
        updateProxyStatusUi();

        // --- SECTION 2: SHIZUKU INTEGRATION ---
        addSectionHeader(root, "2. Привилегии Shell (Shizuku)");

        TextView tvShizukuHelp = new TextView(this);
        tvShizukuHelp.setText("Служба Shizuku позволяет запускать Shell и привилегированные инструменты без Root и без подключения к ПК.");
        tvShizukuHelp.setTextColor(Color.parseColor("#AAAAAA"));
        tvShizukuHelp.setTextSize(12);
        tvShizukuHelp.setPadding(0, 0, 0, dp(8));
        root.addView(tvShizukuHelp);

        Button btnRequestShizuku = createButton("⚡ Запросить разрешение Shizuku");
        btnRequestShizuku.setBackgroundColor(Color.parseColor("#43A047"));
        btnRequestShizuku.setOnClickListener(v -> requestShizukuPermission());
        root.addView(btnRequestShizuku);

        Button btnTestShizuku = createButton("🧪 Проверить Shell (whoami / id)");
        btnTestShizuku.setBackgroundColor(Color.parseColor("#1E88E5"));
        btnTestShizuku.setOnClickListener(v -> testShizukuShell());
        root.addView(btnTestShizuku);

        Button btnOpenShizukuApp = createButton("📲 Открыть приложение Shizuku");
        btnOpenShizukuApp.setBackgroundColor(Color.parseColor("#37474F"));
        btnOpenShizukuApp.setOnClickListener(v -> openShizukuApp());
        root.addView(btnOpenShizukuApp);

        tvShizukuStatus = new TextView(this);
        tvShizukuStatus.setTextSize(12);
        tvShizukuStatus.setTypeface(Typeface.MONOSPACE);
        tvShizukuStatus.setPadding(0, dp(6), 0, dp(16));
        root.addView(tvShizukuStatus);

        updateShizukuStatusUi();

        // --- SECTION 3: AUTO-UPDATE & ROLLBACK ---
        addSectionHeader(root, "3. Обновления и откат (Ядро / Обход)");

        TextView tvUpdateInfo = new TextView(this);
        tvUpdateInfo.setTextColor(Color.parseColor("#CCCCCC"));
        tvUpdateInfo.setTextSize(12);
        tvUpdateInfo.setTypeface(Typeface.MONOSPACE);
        tvUpdateInfo.setPadding(0, 0, 0, dp(8));
        String updateStatus = "Версия APK: " + com.agy.updater.UpdatePrefs.getCurrentVersionName(this)
                + " (code " + com.agy.updater.UpdatePrefs.getCurrentVersionCode(this) + ")"
                + "\nЯдро: " + com.agy.updater.UpdatePrefs.getInstalledCoreVersion(this)
                + "\nОбход: " + com.agy.updater.UpdatePrefs.getInstalledBypassVersion(this);
        if (com.agy.updater.UpdatePrefs.hasBackup(this)) {
            updateStatus += "\nБэкап: " + com.agy.updater.UpdatePrefs.getBackupSummary(this);
        }
        tvUpdateInfo.setText(updateStatus);
        root.addView(tvUpdateInfo);

        Button btnCheckUpdates = createButton("🔄 Проверить обновления");
        btnCheckUpdates.setBackgroundColor(Color.parseColor("#1976D2"));
        btnCheckUpdates.setOnClickListener(v -> {
            com.agy.updater.UpdatePrefs.clearSkippedAndRemind(this);
            com.agy.updater.UpdateUiHelper.checkManual(this, null);
        });
        root.addView(btnCheckUpdates);

        if (com.agy.updater.UpdatePrefs.hasBackup(this)) {
            Button btnRollback = createButton("⏪ Откатить обновление");
            btnRollback.setBackgroundColor(Color.parseColor("#D84315"));
            btnRollback.setOnClickListener(v -> com.agy.updater.UpdateUiHelper.confirmAndRollback(this));
            root.addView(btnRollback);
        }

        // Close button
        Button btnClose = createButton("Закрыть");
        btnClose.setBackgroundColor(Color.parseColor("#2A2A2E"));
        btnClose.setOnClickListener(v -> finish());
        root.addView(btnClose);

        TextView tvAuthor = new TextView(this);
        tvAuthor.setText("сделано @bananchik0901 обход @nova_txt");
        tvAuthor.setTextSize(14);
        tvAuthor.setTypeface(null, Typeface.BOLD);
        tvAuthor.setTextColor(Color.parseColor("#B0BEC5"));
        tvAuthor.setPadding(0, dp(14), 0, dp(4));
        root.addView(tvAuthor);

        setContentView(scrollView);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateProxyStatusUi();
        updateShizukuStatusUi();
        if (awaitingPaidStorefrontReturn) {
            awaitingPaidStorefrontReturn = false;
            autoVerifyPaidAfterStorefront();
        }
    }

    private void updateProxyStatusUi() {
        String summary = BypassProxyServer.getStatusSummary(this);
        tvProxyStatus.setText(summary);
        if (summary.startsWith("🟢")) {
            tvProxyStatus.setTextColor(Color.parseColor("#81C784"));
        } else if (summary.startsWith("💎")) {
            tvProxyStatus.setTextColor(Color.parseColor("#64B5F6"));
        } else if (summary.startsWith("🔴")) {
            tvProxyStatus.setTextColor(Color.parseColor("#E57373"));
        } else {
            tvProxyStatus.setTextColor(Color.parseColor("#B0BEC5"));
        }
        if (tvPaidStatus != null) {
            String cached = PaidGatewayClient.getCachedStatus(this);
            tvPaidStatus.setText(cached.isEmpty() ? "Статус PAID: устройство не привязано" : cached);
        }
        boolean paidActive = BypassProxyServer.isPaidEnabled(this);
        updatingSwitches = true;
        if (swPaid != null) swPaid.setChecked(paidActive);
        if (swBypass != null) {
            if (paidActive) {
                swBypass.setChecked(false);
                swBypass.setEnabled(false);
            } else {
                swBypass.setChecked(BypassProxyServer.isProxyEnabled(this));
                swBypass.setEnabled(true);
            }
        }
        updatingSwitches = false;
    }

    private void openPaidStorefront() {
        tvPaidStatus.setText("Регистрация устройства и открытие Витрины...");
        new Thread(() -> {
            String urlToOpen;
            String warnMsg = null;
            try {
                urlToOpen = PaidGatewayClient.registerAndGetStorefrontUrl(this);
            } catch (Exception e) {
                urlToOpen = "https://nova.gratis/store/#code=" + PaidGatewayClient.getDeviceCodeSafe(this);
                warnMsg = "Не удалось заранее зарегистрировать устройство (" + e.getMessage() + "), открываем Витрину напрямую";
            }
            final String finalUrl = urlToOpen;
            final String finalWarn = warnMsg;
            runOnUiThread(() -> {
                if (finalWarn != null) {
                    Toast.makeText(this, finalWarn, Toast.LENGTH_LONG).show();
                }
                tvPaidStatus.setText("Открыта Витрина. Вернитесь сюда после привязки — статус подтянется автоматически.");
                awaitingPaidStorefrontReturn = true;
                try {
                    Intent browserIntent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(finalUrl));
                    startActivity(browserIntent);
                } catch (Exception ex) {
                    awaitingPaidStorefrontReturn = false;
                    copyText(finalUrl, "Ссылка на Витрину");
                    Toast.makeText(this, "Не удалось открыть браузер, ссылка скопирована", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private void autoVerifyPaidAfterStorefront() {
        if (tvPaidStatus != null) {
            tvPaidStatus.setText("🔄 Проверка автопривязки PAID...");
        }
        new Thread(() -> {
            String lastMsg = null;
            for (int attempt = 0; attempt < 4; attempt++) {
                try {
                    lastMsg = PaidGatewayClient.checkStatus(this);
                    if (PaidGatewayClient.isCachedEligible(this)) {
                        final String okMsg = lastMsg;
                        runOnUiThread(() -> {
                            BypassProxyServer.setPaidEnabled(this, true);
                            updateProxyStatusUi();
                            Toast.makeText(this, "🟢 PAID автоматически привязан и включён!", Toast.LENGTH_LONG).show();
                            if (tvPaidStatus != null) tvPaidStatus.setText(okMsg);
                        });
                        return;
                    }
                } catch (Exception e) {
                    lastMsg = "🔴 " + e.getMessage();
                }
                if (attempt < 3) {
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) { break; }
                }
            }
            final String finalMsg = lastMsg;
            runOnUiThread(() -> {
                updateProxyStatusUi();
                if (finalMsg != null && tvPaidStatus != null) {
                    tvPaidStatus.setText(finalMsg);
                }
            });
        }).start();
    }

    private void connectPaidPin() {
        String pin = etPaidPin.getText().toString().trim();
        if (pin.isEmpty()) {
            Toast.makeText(this, "Введите 8-значный PIN-код!", Toast.LENGTH_SHORT).show();
            return;
        }
        tvPaidStatus.setText("Подключение устройства к Витрине...");
        new Thread(() -> {
            try {
                final String msg = PaidGatewayClient.connectWithPin(this, pin);
                runOnUiThread(() -> {
                    etPaidPin.setText("");
                    if (PaidGatewayClient.isCachedEligible(this)) {
                        BypassProxyServer.setPaidEnabled(this, true);
                        if (swPaid != null) swPaid.setChecked(true);
                    }
                    updateProxyStatusUi();
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    tvPaidStatus.setText("🔴 " + e.getMessage());
                    Toast.makeText(this, "Ошибка PAID: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private void checkPaidStatus() {
        tvPaidStatus.setText("Проверка статуса лицензии PAID...");
        new Thread(() -> {
            try {
                final String msg = PaidGatewayClient.checkStatus(this);
                runOnUiThread(() -> {
                    updateProxyStatusUi();
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    tvPaidStatus.setText("🔴 " + e.getMessage());
                    Toast.makeText(this, "Ошибка проверки PAID: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private void addSectionHeader(LinearLayout parent, String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(15);
        tv.setTextColor(Color.parseColor("#64B5F6"));
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(8), 0, dp(6));
        parent.addView(tv);
    }

    private void copyText(String text, String label) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("AG Command", text));
            Toast.makeText(this, label + " скопирована: " + text, Toast.LENGTH_SHORT).show();
        }
    }

    private Button createButton(String text) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setBackgroundColor(Color.parseColor("#1E88E5"));
        btn.setTextSize(14);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(8));
        btn.setLayoutParams(lp);
        return btn;
    }

    private EditText createEditText(String hint) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(Color.parseColor("#666666"));
        et.setTextColor(Color.WHITE);
        et.setBackgroundColor(Color.parseColor("#1E1E22"));
        et.setTextSize(14);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(8));
        et.setLayoutParams(lp);
        return et;
    }

    private void saveProxyKey() {
        String key = etProxyKey.getText().toString().trim();
        if (key.isEmpty()) {
            Toast.makeText(this, "Введите ключ доступа!", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String msg = BypassProxyServer.updateCredentials(this, key);
            updateProxyStatusUi();
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            etProxyKey.setText("");
        } catch (Exception e) {
            Toast.makeText(this, "Ошибка: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void requestShizukuPermission() {
        if (checkCallingOrSelfPermission(SHIZUKU_PERM) == PackageManager.PERMISSION_GRANTED) {
            updateShizukuStatusUi();
            testShizukuShell();
            return;
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                requestPermissions(new String[]{SHIZUKU_PERM}, REQ_SHIZUKU);
            } else {
                openShizukuApp();
            }
        } catch (Exception e) {
            openShizukuApp();
        }
    }

    private void openShizukuApp() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(SHIZUKU_PKG);
        if (launch != null) {
            startActivity(launch);
        } else {
            Toast.makeText(this, "Приложение Shizuku не установлено", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_SHIZUKU) {
            updateShizukuStatusUi();
            testShizukuShell();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SHIZUKU) {
            updateShizukuStatusUi();
            testShizukuShell();
        }
    }

    private void updateShizukuStatusUi() {
        boolean hasPerm = checkCallingOrSelfPermission(SHIZUKU_PERM) == PackageManager.PERMISSION_GRANTED;
        if (hasPerm) {
            tvShizukuStatus.setText("🟢 Shizuku: Разрешение активно (Shell доступен)");
            tvShizukuStatus.setTextColor(Color.parseColor("#81C784"));
        } else {
            tvShizukuStatus.setText("⚪ Shizuku: Ожидает разрешения (нажмите кнопку выше)");
            tvShizukuStatus.setTextColor(Color.parseColor("#FFB74D"));
        }
    }

    private void testShizukuShell() {
        tvShizukuStatus.setText("Проверка выполнения через Shizuku rish...");
        tvShizukuStatus.setTextColor(Color.parseColor("#64B5F6"));
        new Thread(() -> {
            final String res = shizukuBridge.exec("id");
            runOnUiThread(() -> {
                if (res != null && (res.contains("uid=2000") || res.contains("uid=0"))) {
                    tvShizukuStatus.setText("🟢 Shizuku OK: " + res);
                    tvShizukuStatus.setTextColor(Color.parseColor("#81C784"));
                    Toast.makeText(this, "Shell успешно работает через Shizuku!", Toast.LENGTH_LONG).show();
                } else {
                    tvShizukuStatus.setText("Статус Shizuku: " + res);
                    tvShizukuStatus.setTextColor(Color.parseColor("#FFB74D"));
                }
            });
        }).start();
    }

    private void testSuShell() {
        if (tvRootStatus != null) {
            tvRootStatus.setText("Проверка su...");
        }
        new Thread(() -> {
            final String res = RootDetector.testSu();
            runOnUiThread(() -> {
                if (tvRootStatus != null) {
                    tvRootStatus.setText(res);
                }
                Toast.makeText(this, res, Toast.LENGTH_LONG).show();
            });
        }).start();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
