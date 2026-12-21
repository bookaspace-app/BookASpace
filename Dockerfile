FROM mcr.microsoft.com/dotnet/aspnet:10.0-noble AS base
# Hosts like Coolify run the container health check with curl inside the container, and time zones
# other than UTC need tzdata
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl tzdata \
    && rm -rf /var/lib/apt/lists/*
USER $APP_UID
WORKDIR /app
EXPOSE 8080
EXPOSE 8081

FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
ARG BUILD_CONFIGURATION=Release
WORKDIR /src
COPY ["BookASpace.WebApi/BookASpace.WebApi.csproj", "BookASpace.WebApi/"]
RUN dotnet restore "BookASpace.WebApi/BookASpace.WebApi.csproj"
COPY . .
WORKDIR "/src/BookASpace.WebApi"
RUN dotnet build "BookASpace.WebApi.csproj" -c $BUILD_CONFIGURATION -o /app/build

FROM build AS publish
ARG BUILD_CONFIGURATION=Release
RUN dotnet publish "BookASpace.WebApi.csproj" -c $BUILD_CONFIGURATION -o /app/publish /p:UseAppHost=false
# The migrator goes in the same folder, so a hook that runs in the container can apply the schema:
# dotnet BookASpace.DbMigrator.dll apply. It shares the API's assemblies, so this adds little
RUN dotnet publish "/src/BookASpace.DbMigrator/BookASpace.DbMigrator.csproj" -c $BUILD_CONFIGURATION -o /app/publish /p:UseAppHost=false
# So is the importer, for moving the old database over: dotnet BookASpace.Importer.dll, see BookASpace.Importer/README.md
RUN dotnet publish "/src/BookASpace.Importer/BookASpace.Importer.csproj" -c $BUILD_CONFIGURATION -o /app/publish /p:UseAppHost=false
# Created here so it can be copied below, owned by the app user
RUN mkdir /app/keys

FROM base AS final
WORKDIR /app
COPY --from=publish /app/publish .
# Data Protection key ring (see Program.cs). Mount a persistent volume here to keep users logged in
# across redeploys. Owned by the app user so a new volume mounted over it is writable too.
COPY --from=publish --chown=$APP_UID:$APP_UID /app/keys ./keys
ENV DataProtection__KeysPath=/app/keys
ENTRYPOINT ["dotnet", "BookASpace.WebApi.dll"]
