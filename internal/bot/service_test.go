package bot

import (
	"testing"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

func TestVerificationWindowsRoundUp(t *testing.T) {
	for _, window := range []time.Duration{ordinaryWindow, highChallenge, highRestriction} {
		start := time.Now()
		actual := time.Unix(deadline(window), 0).Sub(start)
		if actual < window || actual > window+2*time.Second {
			t.Fatalf("window %s became %s", window, actual)
		}
	}
}

func TestAppealRestrictionIdentity(t *testing.T) {
	mute := storage.Case{Kind: "mute", Until: 500}
	ban := storage.Case{Kind: "ban"}
	t.Run("matching temporary mute", func(t *testing.T) {
		if !owns(mute, &telego.ChatMemberRestricted{IsMember: true, UntilDate: 500}) {
			t.Fatal("matching mute must be actionable")
		}
	})
	t.Run("replacement permanent mute", func(t *testing.T) {
		if owns(mute, &telego.ChatMemberRestricted{IsMember: true}) {
			t.Fatal("would clear a replacement permanent mute")
		}
	})
	t.Run("replacement permanent ban", func(t *testing.T) {
		if owns(mute, &telego.ChatMemberBanned{}) {
			t.Fatal("would clear a replacement ban")
		}
	})
	t.Run("matching ban", func(t *testing.T) {
		if !owns(ban, &telego.ChatMemberBanned{}) {
			t.Fatal("matching ban must be actionable")
		}
	})
}

func TestOrdinaryVerificationModes(t *testing.T) {
	for _, mode := range []string{"compute", "emoji", "joinChannel"} {
		if !isOrdinaryMode(mode) {
			t.Fatalf("expected %s to be ordinary 90s mode", mode)
		}
	}
	for _, mode := range []string{"highDefense", "off", ""} {
		if isOrdinaryMode(mode) {
			t.Fatalf("did not expect %s to be ordinary 90s mode", mode)
		}
	}
}

func TestTrustAndDryRunPermissions(t *testing.T) {
	restrictAdmin := &telego.ChatMemberAdministrator{CanRestrictMembers: true}
	deleteOnlyAdmin := &telego.ChatMemberAdministrator{CanDeleteMessages: true}
	for _, cmd := range []string{"/trust", "/untrust", "/dryrun"} {
		if !permitted(restrictAdmin, cmd) {
			t.Fatalf("expected restrict admin to be permitted for %s", cmd)
		}
		if permitted(deleteOnlyAdmin, cmd) {
			t.Fatalf("did not expect delete-only admin to be permitted for %s", cmd)
		}
	}
	for _, cmd := range []string{"/setbot", "/help"} {
		if !permitted(deleteOnlyAdmin, cmd) {
			t.Fatalf("expected any admin to be permitted for %s", cmd)
		}
		if permitted(&telego.ChatMemberMember{}, cmd) {
			t.Fatalf("did not expect ordinary member to be permitted for %s", cmd)
		}
	}
}

func TestPanelHelpers(t *testing.T) {
	if got := nextFileMode("off"); got != "delete" {
		t.Fatalf("off -> %s", got)
	}
	if got := nextFileMode("delete"); got != "ban" {
		t.Fatalf("delete -> %s", got)
	}
	if got := nextFileMode("ban"); got != "off" {
		t.Fatalf("ban -> %s", got)
	}
	if got := verifyModeLabel(false, "compute"); got != "❌ 已关闭" {
		t.Fatalf("disabled label got %q", got)
	}
	if got := verifyModeLabel(true, "emoji"); got != "✅ 渐进表情" {
		t.Fatalf("emoji label got %q", got)
	}
	if !isGroupAdmin(&telego.ChatMemberOwner{}) || !isGroupAdmin(&telego.ChatMemberAdministrator{}) {
		t.Fatal("owner/admin should be group admin")
	}
	if isGroupAdmin(&telego.ChatMemberMember{}) {
		t.Fatal("ordinary member must not be group admin")
	}
	foundReverify := false
	for _, c := range adminCommandMenu() {
		if c.Command == "reverify" {
			foundReverify = true
		}
		if len(c.Command) == 0 || len(c.Command) > 32 || len(c.Description) < 3 || len(c.Description) > 256 {
			t.Fatalf("invalid telegram command registration: %+v", c)
		}
	}
	if !foundReverify {
		t.Fatal("admin command menu must register /reverify for Telegram '/' autocomplete")
	}
}

func TestAdvancedAdDetector(t *testing.T) {
	if ok, _ := detectAdvancedAd(&telego.Message{ViaBot: &telego.User{ID: 1}}, ""); ok {
		t.Fatal("harmless music/gif via_bot share without ad signal must not match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{ViaBot: &telego.User{ID: 1}, Text: "私聊我领福利"}, "私聊我领福利"); !ok {
		t.Fatal("via_bot with solicitation signal must match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Story: &telego.Story{ID: 1}}, ""); ok {
		t.Fatal("harmless story share without ad signal must not match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Story: &telego.Story{ID: 1}, Caption: "https://spam.example"}, "https://spam.example"); !ok {
		t.Fatal("story with link must match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{ExternalReply: &telego.ExternalReplyInfo{}, Text: "同意楼上"}, "同意楼上"); ok {
		t.Fatal("normal external reply without ad signal must not match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{ExternalReply: &telego.ExternalReplyInfo{}, Text: "加我领返利"}, "加我领返利"); !ok {
		t.Fatal("external reply with ad signal must match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{ReplyMarkup: &telego.InlineKeyboardMarkup{
		InlineKeyboard: [][]telego.InlineKeyboardButton{{{Text: "ad", URL: "https://example.com"}}},
	}}, ""); !ok {
		t.Fatal("expected inline URL button to match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Text: "在 家 兼 职 日结"}, "在 家 兼 职 日结"); !ok {
		t.Fatal("expected spaced built-in phrase to match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Text: "私聊我领取高薪返利福利"}, "私聊我领取高薪返利福利"); !ok {
		t.Fatal("expected solicitation intent to match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Text: "今天天气不错，大家吃午饭了吗"}, "今天天气不错，大家吃午饭了吗"); ok {
		t.Fatal("ordinary chat should not match")
	}
	sevenIcons := make([]telego.MessageEntity, 7)
	for i := range sevenIcons {
		sevenIcons[i] = telego.MessageEntity{Type: telego.EntityTypeCustomEmoji}
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Caption: "New model prompt list with icons", CaptionEntities: sevenIcons}, "New model prompt list with icons"); ok {
		t.Fatal("normal tech post with 7 custom emojis should not be flagged as ad")
	}
	twelveIcons := make([]telego.MessageEntity, 12)
	for i := range twelveIcons {
		twelveIcons[i] = telego.MessageEntity{Type: telego.EntityTypeCustomEmoji}
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Text: "emoji wall", Entities: twelveIcons}, "emoji wall"); !ok {
		t.Fatal("12+ custom emoji spam wall should still match")
	}
	eightIcons := make([]telego.MessageEntity, 8)
	for i := range eightIcons {
		eightIcons[i] = telego.MessageEntity{Type: telego.EntityTypeCustomEmoji}
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Text: "私聊我领取福利", Entities: eightIcons}, "私聊我领取福利"); !ok {
		t.Fatal("8+ custom emojis with solicitation intent should match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Text: "小额收款放马过涞\n无套路，无压金   @hris15s"}, "小额收款放马过涞\n无套路，无压金   @hris15s"); !ok {
		t.Fatal("gray-market payment spam with homophones and @username must match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Text: "稳定下发走账 @testspam1"}, "稳定下发走账 @testspam1"); !ok {
		t.Fatal("@username with money-laundering benefit keyword must match")
	}
	if ok, _ := detectAdvancedAd(&telego.Message{Text: "@alice 晚上一起打游戏吗"}, "@alice 晚上一起打游戏吗"); ok {
		t.Fatal("normal @mention chat must not be flagged")
	}
	if isRiskyLinkHost("miui.com") || isRiskyLinkHost("right.com.cn") || isRiskyLinkHost("docs.rs") {
		t.Fatal("ordinary websites must not be flagged as risky link hosts")
	}
	if !isRiskyLinkHost("bit.ly") || !isRiskyLinkHost("wa.me") || !isRiskyLinkHost("185.12.34.56") || !isRiskyLinkHost("promo.icu") {
		t.Fatal("shortlinks, raw IP URLs, and spam TLDs must be flagged as risky link hosts")
	}
}

func TestChineseAntiObfuscationAndFalsePositiveSafety(t *testing.T) {
	spamSamples := []string{
		"曰入.伍仟.有吱富宝就能做\n@cpxing",
		"囸入_叁仟_有支富宝就能做",
		"日.入.5.k+，手机可做，一单一洁",
		"只要有薇信和银行咔就可以做，一单200米",
		"有 zfb 就能做 @spam_worker",
		"支亻寸宝代收 足包分车队",
		"长期高价收微信号闲鱼号",
		"租支付宝实名号 @buyer99",
		"菠菜娱乐棋牌代理",
		"同城约泡全国空酱",
	}
	for _, sample := range spamSamples {
		if ok, reason := detectAdvancedAd(&telego.Message{Text: sample}, sample); !ok {
			t.Fatalf("expected obfuscated spam %q to be caught", sample)
		} else if reason == "" {
			t.Fatalf("expected non-empty reason for %q", sample)
		}
	}

	safeChatSamples := []string{
		"@alice 京东优惠券还有吗",
		"@kurumi 什么时候发群福利",
		"@bob 我昨晚提现还没到账",
		"@charlie 租房押金退了吗",
		"你有支付宝吗？转你50块早饭钱",
		"路由器的 VXLAN 和 AVX2 编译免费资源",
		"git@github.com:user/repo.git 提交了返利模块修复",
		"晚上吃炒菠菜面",
		"听说送外卖日入300挺辛苦的",
		"这英雄有手就行，随便上分",
	}
	for _, sample := range safeChatSamples {
		if ok, reason := detectAdvancedAd(&telego.Message{Text: sample}, sample); ok {
			t.Fatalf("normal chat %q must NOT be flagged as ad (got %s)", sample, reason)
		}
	}
}

func TestForeignScriptRelaxationAndSpamDetection(t *testing.T) {
	safeRussian := []string{
		"Привет, как дела?",
		"Спасибо большое, я сама это сделала 😅",
		"@kurumi Сегодня телеграм опять обновился, почти каждый день обновления",
	}
	for _, s := range safeRussian {
		msg := &telego.Message{Text: s}
		if nonTargetScriptSpam(msg, s, messageLinks(msg, s)) {
			t.Fatalf("normal Russian chat %q must not be flagged as foreign-script spam", s)
		}
	}

	ruLinkSpam := "Зарабатывай от 5000 рублей в день без вложений, переходи https://spam.example"
	ruLinkMsg := &telego.Message{Text: ruLinkSpam}
	if !nonTargetScriptSpam(ruLinkMsg, ruLinkSpam, messageLinks(ruLinkMsg, ruLinkSpam)) {
		t.Fatal("Russian promo message with external link must be flagged")
	}

	ruFloodWall := "Зарабатывай каждый день без вложений и риска в нашей новой команде специалистов по арбитражу трафика и криптовалютным сделкам с гарантированной выплатой сразу на карту любого банка без задержек и комиссий прямо сейчас"
	ruWallMsg := &telego.Message{Text: ruFloodWall}
	if !nonTargetScriptSpam(ruWallMsg, ruFloodWall, nil) {
		t.Fatal("160+ letter foreign-script flood wall must be flagged")
	}
}

func TestRepeatContactSpamAndTextMentionTarget(t *testing.T) {
	svc := &Service{Username: "RezeGuardBot"}
	text := "需要定制海外物流渠道的老板来聊 @novel_channel88"
	for i := 1; i <= 2; i++ {
		if prev, hit := svc.checkRepeatContactSpam(-1001, 42, &telego.Message{MessageID: 10 + i, Text: text}, text, false); hit || len(prev) != 0 {
			t.Fatalf("attempt %d should not trigger repeat contact spam yet", i)
		}
	}
	prev, hit := svc.checkRepeatContactSpam(-1001, 42, &telego.Message{MessageID: 13, Text: text}, text, false)
	if !hit || len(prev) != 2 || prev[0] != 11 || prev[1] != 12 {
		t.Fatalf("3rd identical contact promo must trigger and return prior IDs, hit=%v prev=%v", hit, prev)
	}

	// Verify moderationTarget extracts user ID and trailing duration from Telegram text_mention entity.
	cmdText := "/mute Licorice, liquorice 20m"
	msg := &telego.Message{
		Text: cmdText,
		Entities: []telego.MessageEntity{
			{Type: telego.EntityTypeBotCommand, Offset: 0, Length: 5},
			{Type: telego.EntityTypeTextMention, Offset: 6, Length: 19, User: &telego.User{ID: 8833885408, FirstName: "Licorice, liquorice"}},
		},
	}
	uid, rest := moderationTarget(msg, []string{"Licorice,", "liquorice", "20m"})
	if uid != 8833885408 || len(rest) != 1 || rest[0] != "20m" {
		t.Fatalf("unexpected text_mention target parse: uid=%d rest=%v", uid, rest)
	}
}

func TestNightWindowAndCommands(t *testing.T) {
	if !inNightWindow(23, 23, 7) || !inNightWindow(3, 23, 7) || inNightWindow(12, 23, 7) {
		t.Fatal("overnight window 23-7 mismatch")
	}
	if !inNightWindow(14, 13, 15) || inNightWindow(16, 13, 15) {
		t.Fatal("daytime window 13-15 mismatch")
	}
	deleteAdmin := &telego.ChatMemberAdministrator{CanDeleteMessages: true}
	restrictAdmin := &telego.ChatMemberAdministrator{CanRestrictMembers: true}
	if !permitted(deleteAdmin, "/purge") || permitted(restrictAdmin, "/purge") {
		t.Fatal("/purge should require CanDeleteMessages")
	}
	if !permitted(restrictAdmin, "/warn") || permitted(deleteAdmin, "/warn") {
		t.Fatal("/warn should require CanRestrictMembers")
	}
	if !permitted(restrictAdmin, "/nightmode") || permitted(deleteAdmin, "/nightmode") {
		t.Fatal("/nightmode should require CanRestrictMembers")
	}
	if !permitted(restrictAdmin, "/copycfg") || permitted(deleteAdmin, "/copycfg") {
		t.Fatal("/copycfg should require CanRestrictMembers")
	}
	if !permitted(deleteAdmin, "/start") {
		t.Fatal("/start in group should be permitted for admins")
	}
}

func TestHybridModeHelpersAndServiceMessages(t *testing.T) {
	defaults := parseHybridModes("")
	if len(defaults) != 2 || defaults[0] != "compute" || defaults[1] != "emoji" {
		t.Fatalf("unexpected default hybrid pool: %v", defaults)
	}
	toggled := toggleHybridMode("compute,emoji", "highDefense")
	if toggled != "compute,emoji,highDefense" {
		t.Fatalf("add mode failed: %s", toggled)
	}
	toggled = toggleHybridMode("compute", "compute")
	if toggled != "compute" {
		t.Fatalf("must keep at least one mode in pool: %s", toggled)
	}
	if !serviceMessage(&telego.Message{GroupChatCreated: true}) {
		t.Fatal("GroupChatCreated should be detected as service message")
	}
	if !serviceMessage(&telego.Message{VideoChatStarted: &telego.VideoChatStarted{}}) {
		t.Fatal("VideoChatStarted should be detected as service message")
	}
	if !serviceMessage(&telego.Message{ForumTopicCreated: &telego.ForumTopicCreated{}}) {
		t.Fatal("ForumTopicCreated should be detected as service message")
	}
	if verifyModeLabel(true, "hybrid") != "✅ 混合随机" {
		t.Fatal("hybrid mode label mismatch")
	}
	if !isPrivateChallenge(storage.Verification{Mode: "highDefense"}) || !isPrivateChallenge(storage.Verification{Mode: "compute", Entry: 10}) {
		t.Fatal("isPrivateChallenge should match highDefense or group-jump entry")
	}
	if isPrivateChallenge(storage.Verification{Mode: "compute", Entry: 0}) {
		t.Fatal("in-group compute without entry must not be classified as private challenge")
	}
	markup := highChoiceButtons("523455", func(v string) string { return "hk:1:" + v })
	if len(markup.InlineKeyboard) != 3 {
		t.Fatalf("expected 3 rows of 2 choice buttons, got %d rows", len(markup.InlineKeyboard))
	}
	foundAnswer := false
	seen := map[string]bool{}
	for _, row := range markup.InlineKeyboard {
		if len(row) != 2 {
			t.Fatalf("expected 2 buttons per row, got %d", len(row))
		}
		for _, btn := range row {
			if len(btn.Text) != 6 || seen[btn.Text] {
				t.Fatalf("invalid or duplicate choice button %q", btn.Text)
			}
			seen[btn.Text] = true
			if btn.Text == "523455" {
				foundAnswer = true
			}
		}
	}
	if !foundAnswer {
		t.Fatal("highChoiceButtons must include the real answer")
	}
}
