package bot

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
)

func ownsVerificationMute(v storage.Verification, member telego.ChatMember) bool {
	m, ok := member.(*telego.ChatMemberRestricted)
	return ok && v.MuteUntil > 0 && m.IsMember && m.UntilDate == v.MuteUntil &&
		!m.CanSendMessages && !m.CanSendAudios && !m.CanSendDocuments && !m.CanSendPhotos &&
		!m.CanSendVideos && !m.CanSendVideoNotes && !m.CanSendVoiceNotes && !m.CanSendPolls &&
		!m.CanSendOtherMessages && !m.CanAddWebPagePreviews
}

// The caller holds the member lock and has authenticated the answer.
func (s *Service) beginVerificationRelease(ctx context.Context, v storage.Verification, origin int64) (string, error) {
	if err := s.Store.BeginVerificationRelease(ctx, v.ID, time.Now().Unix()); err != nil {
		if errors.Is(err, storage.ErrStale) {
			return "验证已失效。", nil
		}
		return "", err
	}
	return s.finishVerificationRelease(ctx, v, origin)
}

// A recorded correct answer can only retry release. It never returns to timeout enforcement.
func (s *Service) finishVerificationRelease(ctx context.Context, v storage.Verification, origin int64) (string, error) {
	current, err := s.member(ctx, v.Group, v.User)
	if err != nil {
		return "", err
	}
	state, response := "verified", "✅ 验证通过。"
	if ownsVerificationMute(v, current) {
		if err := s.mute(ctx, v.Group, v.User, 0, true); err != nil {
			return "", err
		}
	} else if current.MemberStatus() != telego.MemberStatusMember {
		state, response = "cancelled", "限制状态已变化，请联系管理员。"
	}
	final, cancel := context.WithTimeout(context.WithoutCancel(ctx), 4*time.Second)
	defer cancel()
	if err := s.Store.FinishVerification(final, v.ID, state); err != nil {
		return "", err
	}
	if v.Prompt > 0 {
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(origin), MessageID: v.Prompt})
	}
	if v.Entry > 0 {
		_ = s.API.DeleteMessage(ctx, &telego.DeleteMessageParams{ChatID: chat(v.Group), MessageID: v.Entry})
	}
	if state == "verified" && origin == v.User {
		label := fmt.Sprintf("群 %d", v.Group)
		if g, gErr := s.Store.Group(final, v.Group); gErr == nil {
			label = groupDisplayName(g.Name, v.Group)
		}
		_ = s.sendText(final, v.User, fmt.Sprintf("✅ 验证通过！你在「%s」的发言限制已解除，现在可以回到群里聊天啦～", label))
	}
	return response, nil
}
