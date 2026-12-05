package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/url"
	"os"
	"regexp"
	"strings"

	"github.com/go-sql-driver/mysql"
)

const Version = "0.1.5"

type Config struct {
	Bot struct {
		Mode, Name, Token, Path, SecretToken string
	} `json:"botConfig"`
	Groups struct {
		Status    string
		WhiteList []string
	} `json:"groupLimit"`
	WebhookSecret string `json:"-"`
}

var webhookToken = regexp.MustCompile("^[A-Za-z0-9_-]{1,256}$")

func Load(path string) (Config, error) {
	f, err := os.Open(path)
	if err != nil {
		return Config{}, err
	}
	defer f.Close()
	return Decode(io.LimitReader(f, 1<<20), os.Getenv("REZE_WEBHOOK_SECRET"))
}

func Decode(r io.Reader, webhookSecret string) (Config, error) {
	var c Config
	decoder := json.NewDecoder(r)
	if err := decoder.Decode(&c); err != nil {
		return c, fmt.Errorf("invalid config.json: %w", err)
	}
	if err := decoder.Decode(new(any)); err != io.EOF {
		return c, errors.New("unexpected data after config.json object")
	}
	if c.Bot.Token == "" {
		return c, errors.New("botConfig.token is required")
	}
	switch c.Bot.Mode {
	case "longPolling":
	case "webhook":
		target, err := url.Parse(c.Bot.Path)
		if err != nil || target.Scheme != "https" || target.Host == "" || target.User != nil || target.Fragment != "" {
			return c, errors.New("botConfig.path must be an HTTPS webhook URL")
		}
		c.WebhookSecret = webhookSecret
		if c.WebhookSecret == "" {
			c.WebhookSecret = c.Bot.SecretToken
		}
		if !webhookToken.MatchString(c.WebhookSecret) {
			return c, errors.New("webhook mode requires a valid secret")
		}
	default:
		return c, errors.New("botConfig.mode must be longPolling or webhook")
	}
	if c.Groups.Status != "" && c.Groups.Status != "open" && c.Groups.Status != "close" {
		return c, errors.New("groupLimit.status must be open or close")
	}
	return c, nil
}

func (c Config) AllowsGroup(id string) bool {
	if c.Groups.Status != "open" {
		return true
	}
	for _, group := range c.Groups.WhiteList {
		if strings.TrimSpace(group) == id {
			return true
		}
	}
	return false
}

func MySQLDSN(env func(string) string) (string, error) {
	if dsn := env("REZE_MYSQL_DSN"); dsn != "" {
		if _, err := mysql.ParseDSN(dsn); err != nil {
			return "", errors.New("invalid REZE_MYSQL_DSN")
		}
		return dsn, nil
	}
	jdbc := env("SPRING_DATASOURCE_URL")
	if jdbc == "" {
		jdbc = "jdbc:mysql://mysql:3306/bot"
	}
	if !strings.HasPrefix(jdbc, "jdbc:mysql://") {
		return "", errors.New("SPRING_DATASOURCE_URL must be a MySQL JDBC URL")
	}
	u, err := url.Parse(strings.TrimPrefix(jdbc, "jdbc:"))
	if err != nil || u.Hostname() == "" || u.User != nil || strings.Trim(u.Path, "/") == "" || u.Fragment != "" {
		return "", errors.New("invalid SPRING_DATASOURCE_URL")
	}
	username := env("SPRING_DATASOURCE_USERNAME")
	if username == "" {
		return "", errors.New("SPRING_DATASOURCE_USERNAME is required")
	}
	port := u.Port()
	if port == "" {
		port = "3306"
	}
	cfg := mysql.NewConfig()
	cfg.User, cfg.Passwd = username, env("SPRING_DATASOURCE_PASSWORD")
	cfg.Net, cfg.Addr, cfg.DBName = "tcp", net.JoinHostPort(u.Hostname(), port), strings.TrimPrefix(u.Path, "/")
	cfg.Params = map[string]string{"charset": "utf8mb4"}
	if strings.EqualFold(u.Query().Get("useSSL"), "true") || strings.EqualFold(u.Query().Get("requireSSL"), "true") {
		cfg.TLSConfig = "true"
	}
	return cfg.FormatDSN(), nil
}
