FROM golang:1.27.4-alpine3.23 AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd ./cmd
COPY internal ./internal
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /rezeguardbot ./cmd/rezeguardbot

FROM scratch
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /rezeguardbot /rezeguardbot
WORKDIR /app
ENV REZE_CONFIG=/app/config.json
EXPOSE 8080
ENTRYPOINT ["/rezeguardbot"]
