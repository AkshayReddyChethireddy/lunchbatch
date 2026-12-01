FROM golang:1.22-alpine AS build
WORKDIR /src
COPY go.mod ./
COPY . .
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/dispatch-worker ./cmd/dispatch-worker

FROM gcr.io/distroless/static-debian12:nonroot
COPY --from=build /out/dispatch-worker /dispatch-worker
EXPOSE 8090
ENTRYPOINT ["/dispatch-worker"]
