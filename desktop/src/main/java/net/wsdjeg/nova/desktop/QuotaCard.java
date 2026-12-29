package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import net.wsdjeg.nova.ProviderQuota;
import net.wsdjeg.nova.QuotaBalance;
import net.wsdjeg.nova.QuotaMeter;

/**
 * 账户计量卡片（订阅窗口 + 账户余额）
 *
 * 与 Android 端 SessionSettingsActivity#renderQuota 的呈现规则一致：
 * - 每个 meter 一行：窗口名 + 进度条 + 百分比（百分比按 70 / 90 阈值变色）
 * - 余额一行：金额保留服务端原样字符串（"110.00"），不转数值
 * - 判空用 ProviderQuota#hasData()（窗口或余额任一非空），不是 hasMeters()
 * - percent 的方向（已用 / 剩余）由 provider 决定，原样呈现不取反
 * - supported=false 时调用方直接隐藏整张卡，本类不渲染任何"不支持"提示
 */
final class QuotaCard extends VBox {

    private final VBox metersBox = new VBox(6);
    private final Label statusLabel = new Label();
    private final Label ageLabel = new Label();

    QuotaCard() {
        super(6);
        setPadding(new Insets(8));
        setStyle("-fx-background-color: #FAFAFA; -fx-background-radius: 4;"
                + " -fx-border-color: #DDDDDD; -fx-border-radius: 4;");

        statusLabel.setStyle("-fx-text-fill: #666666;");
        ageLabel.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px;");
        hide(statusLabel);
        hide(ageLabel);

        getChildren().addAll(metersBox, statusLabel, ageLabel);
    }

    /** 占位文案（加载中 / 拉取失败 / 数值过期） */
    void showStatus(String text) {
        statusLabel.setText(text);
        statusLabel.setVisible(true);
        statusLabel.setManaged(true);
    }

    /**
     * 渲染一份 provider 快照
     *
     * 没有数值（hasData() == false）时只显示占位文案，不伪造 0%。
     */
    void render(ProviderQuota quota) {
        metersBox.getChildren().clear();
        hide(statusLabel);
        hide(ageLabel);

        if (!quota.hasData()) {
            showStatus(quota.isFailed() ? t("配额拉取失败") : t("配额加载中…"));
            return;
        }

        for (QuotaMeter meter : quota.getMeters()) {
            metersBox.getChildren().add(buildMeterRow(meter));
        }
        if (quota.hasBalance()) {
            metersBox.getChildren().add(buildBalanceRow(quota.getBalance()));
        }
        if (quota.isFailed()) {
            // 数值是上一次成功的快照，标注出来避免误当成实时数据
            showStatus(t("上一次拉取失败，显示的是缓存数值"));
        }
        if (quota.getAgeMs() >= 0) {
            long seconds = quota.getAgeMs() / 1000L;
            ageLabel.setText(seconds >= 60
                    ? t("更新于 {0} 分钟前", seconds / 60L)
                    : t("更新于 {0} 秒前", seconds));
            ageLabel.setVisible(true);
            ageLabel.setManaged(true);
        }
    }

    private HBox buildMeterRow(QuotaMeter meter) {
        Label name = new Label(meter.getLabel());
        name.setPrefWidth(48);
        name.setStyle("-fx-text-fill: #333333;");

        ProgressBar bar = new ProgressBar(meter.getPercent() / 100.0);
        bar.setPrefWidth(160);
        HBox.setHgrow(bar, Priority.SOMETIMES);

        Label percent = new Label(meter.getPercent() + "%");
        percent.setPrefWidth(44);
        percent.setAlignment(Pos.CENTER_RIGHT);
        if (meter.getPercent() >= 90) {
            percent.setStyle("-fx-text-fill: #B00020;");
        } else if (meter.getPercent() >= 70) {
            percent.setStyle("-fx-text-fill: #B26A00;");
        } else {
            percent.setStyle("-fx-text-fill: #333333;");
        }

        HBox row = new HBox(8, name, bar, percent);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private VBox buildBalanceRow(QuotaBalance balance) {
        Label caption = new Label(t("账户余额"));
        caption.setStyle("-fx-text-fill: #333333;");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Label amount = new Label(balance.format());
        amount.setStyle("-fx-font-family: monospace; -fx-font-size: 13px; "
                + (balance.isAvailable() ? "-fx-text-fill: #333333;" : "-fx-text-fill: #B00020;"));

        HBox top = new HBox(8, caption, spacer, amount);
        top.setAlignment(Pos.CENTER_LEFT);

        VBox box = new VBox(2, top);

        if (!balance.isAvailable()) {
            // available=false 由 provider 直给（DeepSeek：调用会被 402 拒绝），
            // 金额仍照常打印，只把副行换成告警文案
            Label warn = new Label(t("不可用（调用会被拒绝）"));
            warn.setStyle("-fx-text-fill: #B00020; -fx-font-size: 11px;");
            box.getChildren().add(warn);
            return box;
        }

        StringBuilder detail = new StringBuilder();
        if (balance.hasGranted()) {
            detail.append(t("赠送 {0}", balance.formatAmount(balance.getGranted())));
        }
        if (balance.hasToppedUp()) {
            if (detail.length() > 0) {
                detail.append(" · ");
            }
            detail.append(t("充值 {0}", balance.formatAmount(balance.getToppedUp())));
        }
        if (detail.length() > 0) {
            Label detailLabel = new Label(detail.toString());
            detailLabel.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
            box.getChildren().add(detailLabel);
        }
        return box;
    }

    private static void hide(Label label) {
        label.setVisible(false);
        label.setManaged(false);
    }
}

