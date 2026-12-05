package main

import (
	"context"
	"crypto/subtle"
	"database/sql"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/kurumiZafkiel12/RezeGuardBot/internal/bot"
	"github.com/kurumiZafkiel12/RezeGuardBot/internal/config"
	"github.com/kurumiZafkiel12/RezeGuardBot/internal/storage"
	"github.com/mymmrac/telego"
	"github.com/mymmrac/telego/telegoapi"
	"github.com/redis/go-redis/v9"
)

var allowedUpdates = []string{"message", "edited_message", "chat_member", "my_chat_member", "callback_query", "chat_join_request"}

func main() {
	defaultPath := os.Getenv("REZE_CONFIG")
	if defaultPath == "" {
		defaultPath = "config.json"
	}
	path := flag.String("config", defaultPath, "path to config.json")
	listen := flag.String("listen", ":8080", "webhook listen address")
	check := flag.Bool("check", false, "check storage connectivity and schema")
	version := flag.Bool("version", false, "print version and exit")
	flag.Parse()
	if *version {
		fmt.Println(config.Version)
		return
	}
	log := slog.New(slog.NewTextHandler(os.Stderr, nil))
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if err := run(ctx, log, *path, *listen, *check); err != nil && ctx.Err() == nil {
		log.Error("bot stopped", "stage", err.Error())
		os.Exit(1)
	}
}

func run(ctx context.Context, log *slog.Logger, path, addr string, check bool) error {
	cfg, err := config.Load(path)
	if err != nil {
		return errors.New("config.json could not be loaded")
	}
	dsn, err := config.MySQLDSN(os.Getenv)
	if err != nil {
		return err
	}
	db, err := sql.Open("mysql", dsn)
	if err != nil {
		return errors.New("could not configure MySQL")
	}
	defer db.Close()
	db.SetMaxOpenConns(6)
	db.SetMaxIdleConns(3)
	db.SetConnMaxLifetime(5 * time.Minute)

	options := &redis.Options{Addr: "redis:6379", Protocol: 2, DisableIdentity: true, PoolSize: 4}
	if raw := os.Getenv("REZE_REDIS_URL"); raw != "" {
		options, err = redis.ParseURL(raw)
		if err != nil {
			return errors.New("invalid REZE_REDIS_URL")
		}
		options.Protocol = 2
		options.DisableIdentity = true
		options.PoolSize = 4
	}
	cache := redis.NewClient(options)
	defer cache.Close()
	repo := storage.MySQL{DB: db}
	startup, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	if err := cache.Ping(startup).Err(); err != nil {
		return errors.New("Redis readiness check failed")
	}
	if err := db.PingContext(startup); err != nil {
		return errors.New("MySQL connection failed")
	}
	if err := repo.CheckLegacy(startup); err != nil {
		return errors.New("legacy MySQL schema check failed")
	}
	if check {
		fmt.Println("storage checks passed")
		return nil
	}
	if err := repo.Initialize(startup); err != nil {
		return errors.New("MySQL schema initialization failed")
	}
	client := &http.Client{
		Timeout:       35 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
	settings := []telego.BotOption{telego.WithHTTPClient(client), telego.WithDiscardLogger()}
	if local := os.Getenv("REZE_TELEGRAM_LOCAL_API"); local != "" {
		target, err := url.Parse(local)
		if err != nil || target.Scheme != "http" || target.User != nil || target.Port() == "" ||
			target.Path != "" || target.RawQuery != "" || target.Fragment != "" ||
			!net.ParseIP(target.Hostname()).IsLoopback() {
			return errors.New("test Telegram API must be an HTTP loopback address")
		}
		settings = append(settings, telego.WithAPIServer(local))
	}
	api, err := telego.NewBot(cfg.Bot.Token, settings...)
	if err != nil {
		return errors.New("Telegram bot configuration rejected")
	}
	self, err := api.GetMe(startup)
	if err != nil || self == nil || self.ID == 0 || self.Username == "" {
		return errors.New("Telegram getMe failed")
	}
	cas := bot.CAS{Key: os.Getenv("REZE_CAS_API_KEY"), Client: &http.Client{
		Timeout: 4 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}
	if cas.Key != "" {
		cas.URL = "https://api.cas.chat/check"
	}
	if local := os.Getenv("REZE_CAS_LOCAL_API"); local != "" {
		u, err := url.Parse(local)
		if err != nil || u.Scheme != "http" || u.User != nil || !net.ParseIP(u.Hostname()).IsLoopback() || u.Path != "/cas/check" || u.RawQuery != "" || u.Fragment != "" {
			return errors.New("invalid local CAS test endpoint")
		}
		cas.URL, cas.Key = local, ""
	}
	svc := &bot.Service{API: api, Store: repo, Sessions: storage.Redis{Client: cache}, CAS: cas,
		Config: cfg, Log: log, Username: self.Username, SelfID: self.ID}
	svc.RegisterCommands(startup)
	if cfg.Bot.Mode == "webhook" {
		return serveWebhook(ctx, startup, svc, addr)
	}
	if err := api.DeleteWebhook(startup, &telego.DeleteWebhookParams{}); err != nil {
		return errors.New("Telegram deleteWebhook failed")
	}
	log.Info("bot ready", "mode", cfg.Bot.Mode, "version", config.Version)
	return withJobs(ctx, svc, func(ctx context.Context) error { return poll(ctx, svc) })
}

func withJobs(ctx context.Context, svc *bot.Service, transport func(context.Context) error) error {
	ctx, cancel := context.WithCancel(ctx)
	finished := make(chan struct{})
	go func() {
		defer close(finished)
		svc.RunJobs(ctx)
	}()
	err := transport(ctx)
	cancel()
	<-finished
	return err
}

func poll(ctx context.Context, svc *bot.Service) error {
	request := &telego.GetUpdatesParams{Timeout: 25, AllowedUpdates: allowedUpdates}
	for ctx.Err() == nil {
		updates, err := svc.API.GetUpdates(ctx, request)
		if err == nil {
			for _, update := range updates {
				if err = dispatch(ctx, svc, update); err != nil {
					break
				}
				request.Offset = update.UpdateID + 1
			}
		}
		if err == nil {
			continue
		}
		svc.Log.Warn("polling update will retry")
		select {
		case <-ctx.Done():
		case <-time.After(time.Second):
		}
	}
	return nil
}

func dispatch(ctx context.Context, svc *bot.Service, update telego.Update) error {
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	if err := svc.Handle(ctx, update); err != nil {
		svc.Log.Warn("Telegram update failed", "update", update.UpdateID, "error_type", fmt.Sprintf("%T", err))
		var telegram *telegoapi.Error
		if errors.As(err, &telegram) && (telegram.ErrorCode == 400 || telegram.ErrorCode == 403) {
			return nil
		}
		return err
	}
	return nil
}

func serveWebhook(ctx, startup context.Context, svc *bot.Service, addr string) error {
	target, _ := url.Parse(svc.Config.Bot.Path)
	route := target.Path
	if route == "" {
		route = "/"
	}
	handler := webhookHandler(route, svc.Config.WebhookSecret, func(req *http.Request, update telego.Update) error {
		return dispatch(req.Context(), svc, update)
	})
	listener, err := net.Listen("tcp", addr)
	if err != nil {
		return errors.New("webhook listener failed")
	}
	defer listener.Close()
	if err := svc.API.SetWebhook(startup, &telego.SetWebhookParams{
		URL: svc.Config.Bot.Path, SecretToken: svc.Config.WebhookSecret, MaxConnections: 1, AllowedUpdates: allowedUpdates,
	}); err != nil {
		return errors.New("Telegram setWebhook failed")
	}
	svc.Log.Info("bot ready", "mode", svc.Config.Bot.Mode, "version", config.Version)
	return withJobs(ctx, svc, func(ctx context.Context) error {
		server := &http.Server{Handler: handler, ReadHeaderTimeout: 3 * time.Second, ReadTimeout: 6 * time.Second,
			WriteTimeout: 15 * time.Second, IdleTimeout: 30 * time.Second}
		finished := make(chan error, 1)
		go func() { finished <- server.Serve(listener) }()
		select {
		case err := <-finished:
			if !errors.Is(err, http.ErrServerClosed) {
				return errors.New("webhook server stopped unexpectedly")
			}
			return nil
		case <-ctx.Done():
			shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			return server.Shutdown(shutdown)
		}
	})
}

func webhookHandler(route, secret string, process func(*http.Request, telego.Update) error) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/healthz":
			w.WriteHeader(http.StatusNoContent)
		case r.URL.Path != route:
			http.NotFound(w, r)
		case r.Method != http.MethodPost:
			w.Header().Set("Allow", http.MethodPost)
			w.WriteHeader(http.StatusMethodNotAllowed)
		case secret == "" || subtle.ConstantTimeCompare([]byte(secret), []byte(r.Header.Get("X-Telegram-Bot-Api-Secret-Token"))) != 1:
			w.WriteHeader(http.StatusUnauthorized)
		default:
			var update telego.Update
			body := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20))
			if err := body.Decode(&update); err != nil || update.UpdateID <= 0 || body.Decode(new(any)) != io.EOF {
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			if err := process(r, update); err != nil {
				w.WriteHeader(http.StatusServiceUnavailable)
				return
			}
			w.WriteHeader(http.StatusNoContent)
		}
	})
}
