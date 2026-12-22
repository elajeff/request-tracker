# Public demo on Azure

A second copy of the [public demo](demo.md) runs on Azure Container Apps with Azure Database for PostgreSQL, at <https://request-tracker.livelybeach-5320fa93.spaincentral.azurecontainerapps.io>. It uses the single image built from `Dockerfile.vercel`, which the [`Image` workflow](../.github/workflows/image.yml) pushes to GitHub's container registry. [Demo mode](demo.md#demo-mode), the [data reset](demo.md#data-reset) and what the variables mean are in the demo guide.

## Creating it

You need an Azure subscription and the Azure CLI. The commands are for PowerShell.

Sign in, add the Container Apps extension and register the resource providers:

```powershell
az login
az extension add --name containerapp --upgrade
az provider register --namespace Microsoft.App --wait
az provider register --namespace Microsoft.DBforPostgreSQL --wait
az provider register --namespace Microsoft.OperationalInsights --wait
```

Fill these in. The server name has to be unique across Azure, using lowercase letters, numbers and hyphens. Stick to letters and digits in the passwords, since `az` is a batch file on Windows and can mangle symbols. The database password needs at least 8 characters with upper case, lower case and a digit, and the demo password at least 12 characters. `<commit-sha>` is the full SHA of a commit on `main` that the `Image` workflow has built.

```powershell
$region = "<region>"
$server = "<server-name>"
$dbPassword = "<database-password>"
$demoPassword = "<demo-password>"
$image = "ghcr.io/elajeff/request-tracker:<commit-sha>"
```

Create the resource group and the database. This is the small Burstable B1ms size with 32 GB of storage. `--public-access 0.0.0.0` lets any resource inside Azure reach the server, which is how the app connects.

```powershell
az group create --name request-tracker --location $region
az postgres flexible-server create --resource-group request-tracker --name $server --location $region `
    --tier Burstable --sku-name Standard_B1ms --storage-size 32 --storage-auto-grow Disabled --version 17 `
    --admin-user rtadmin --admin-password $dbPassword --public-access 0.0.0.0 --yes
az postgres flexible-server db create --resource-group request-tracker --server-name $server --name request_tracker
az postgres flexible-server parameter set --resource-group request-tracker --server-name $server --name azure.extensions --value pg_trgm
```

The search index needs the `pg_trgm` extension, and Azure only lets a database create it once it's listed in `azure.extensions`, which the `parameter set` line does. On a server set up without it, run that line before [updating the image](#updating-and-your-own-builds).

Then the app. It runs at most one replica and none when idle (overdue requests are only raised while one is running), and `--logs-destination none` means the environment doesn't store logs.

```powershell
az containerapp env create --resource-group request-tracker --name rt-env --location $region --logs-destination none
az containerapp create --resource-group request-tracker --name request-tracker --environment rt-env --image $image `
    --ingress external --target-port 8080 --min-replicas 0 --max-replicas 1 --cpu 1.0 --memory 2.0Gi `
    --secrets "db-password=$dbPassword" "demo-password=$demoPassword" `
    --env-vars "SPRING_DATASOURCE_URL=jdbc:postgresql://$server.postgres.database.azure.com:5432/request_tracker?sslmode=require" `
    SPRING_DATASOURCE_USERNAME=rtadmin SPRING_DATASOURCE_PASSWORD=secretref:db-password `
    SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=3 DEMO_PASSWORD=secretref:demo-password
az containerapp show --resource-group request-tracker --name request-tracker --query properties.configuration.ingress.fqdn --output tsv
```

The last command prints the app's host name. Open it with `https://` in front. With no replica running, the first page load has to wait for the app to start; the one I timed took 17.5 seconds.

## Regions

My Azure for Students subscription has a policy that only allows certain regions. A region can also list B1ms in `az postgres flexible-server list-skus --location <region>` and still refuse to create the server: Italy North failed with `SkuNotAvailable`, and Spain Central accepted it. If that happens, change `$region` and `$server` and run the server command again.

## Your own account

The steps for [keeping an account of your own](demo.md#demo-mode) apply here too, with two differences. The database only accepts connections from Azure, so before creating the account from your machine, allow your public IP address:

```powershell
az postgres flexible-server firewall-rule create --resource-group request-tracker --server-name $server --name my-machine --start-ip-address <your-ip>
```

And set `DEMO_OWNER` on the container app instead of in Vercel:

```powershell
az containerapp update --resource-group request-tracker --name request-tracker --set-env-vars DEMO_OWNER=<username>
```

## Updating and your own builds

A new image on the registry doesn't redeploy the app. Point it at the new tag:

```powershell
az containerapp update --resource-group request-tracker --name request-tracker --image ghcr.io/elajeff/request-tracker:<commit-sha>
```

To run a fork's code, enable workflows in the fork's **Actions** tab, change the two image tags in `.github/workflows/image.yml` to your own lowercase `ghcr.io/<user>/request-tracker`, and push to `main`. The image is published after CI passes. Use that name in the commands above. The commands pass no registry login, so check in the package settings that the package is public.

## Cost

Azure for Students includes [750 hours a month of a B1ms PostgreSQL server with 32 GB of storage, for 12 months](https://azure.microsoft.com/free/students). Container Apps has a [free grant per subscription each month](https://learn.microsoft.com/azure/container-apps/billing) of 180,000 vCPU-seconds, 360,000 GiB-seconds and 2 million requests. At 1 vCPU and 2 GiB, that's 50 hours of a running replica.

To delete the app, the database and all its data:

```powershell
az group delete --name request-tracker
```
