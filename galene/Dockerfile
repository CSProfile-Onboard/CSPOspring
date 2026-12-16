# The Galène video server that calls run on (docs/calls-deployment.md). Not part of Spring's image.
FROM golang:1.24-alpine AS build
RUN apk add --no-cache git
RUN git clone --branch galene-1.2.2 --depth 1 https://github.com/jech/galene.git /src
WORKDIR /src
RUN CGO_ENABLED=0 go build -ldflags='-s -w'

FROM alpine:3.21
RUN adduser -D -H galene && mkdir -p /galene/data /galene/groups && chown -R galene /galene
WORKDIR /galene
COPY --from=build /src/galene ./galene
COPY --from=build /src/static ./static
COPY entrypoint.sh ./entrypoint.sh
USER galene
ENTRYPOINT ["sh", "/galene/entrypoint.sh"]
