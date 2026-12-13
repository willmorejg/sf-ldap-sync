// Both apps on Azure Container Apps (docs/azure.md): InsureDirectory's backend and the sample member portal, signing
// in through Microsoft Entra ID. Deployed by azure/deploy.sh into a resource group of its own.
//
// Chosen for cost: the Consumption profile, no copy running while nobody uses an app, no log workspace, no registry
// (the images are public, on ghcr.io) and no storage. At most one copy runs, because sessions are kept in memory.

@description('Region of everything here.')
param location string = resourceGroup().location

@description('Image of the backend (sf-ldap-sync), by digest, so that a new image makes a new revision.')
param backendImage string

@description('Image of the sample member portal (insure-ldap-sample), by digest.')
param sampleImage string

param entraTenantId string
param entraDomain string
param entraAuthority string
param entraApiAppId string

param backendClientId string
@secure()
param backendClientSecret string

param directoryClientId string
@secure()
param directoryClientSecret string

param sampleClientId string
@secure()
param sampleClientSecret string

@description('Salesforce: with false, the Run sync button says it is off.')
param sfEnabled bool = false
param sfLoginUrl string = ''
param sfClientId string = ''
@secure()
param sfClientSecret string = ''
@description('true: the sync logs its writes instead of making them.')
param dryRun bool = true
param sfManagesUnderwritingCompany bool = false

@description('Changes with every deployment, so that the apps restart and read changed secrets.')
param deployedAt string = utcNow()

var directoryName = 'insure-directory'
var sampleName = 'insure-sample'
// An app's address is its name and the environment's domain, so each app can be told its own address.
var directoryUrl = 'https://${directoryName}.${environment.properties.defaultDomain}'
var sampleUrl = 'https://${sampleName}.${environment.properties.defaultDomain}'
// Booleans are lower-cased where they are used: string(true) is 'True' in Azure.
var resources = {
  cpu: json('0.5')
  memory: '1Gi'
}
var scale = {
  minReplicas: 0
  maxReplicas: 1
}
// Salesforce's settings are there only when it is on: Container Apps refuses an empty secret, and the backend does not
// start with an empty SF_LOGIN_URL.
var sfSecrets = !sfEnabled ? [] : [
  { name: 'sf-client-secret', value: sfClientSecret }
]
var sfEnv = !sfEnabled ? [] : [
  { name: 'SF_LOGIN_URL', value: sfLoginUrl }
  { name: 'SF_CLIENT_ID', value: sfClientId }
  { name: 'SF_CLIENT_SECRET', secretRef: 'sf-client-secret' }
]

resource environment 'Microsoft.App/managedEnvironments@2024-03-01' = {
  name: 'acme-insurance'
  location: location
  properties: {
    // No appLogsConfiguration: logs can be followed live, but are not kept (a workspace can cost money).
    workloadProfiles: [
      { name: 'Consumption', workloadProfileType: 'Consumption' }
    ]
  }
}

resource directory 'Microsoft.App/containerApps@2024-03-01' = {
  name: directoryName
  location: location
  properties: {
    environmentId: environment.id
    workloadProfileName: 'Consumption'
    configuration: {
      activeRevisionsMode: 'Single'
      ingress: {
        external: true
        targetPort: 8080
        allowInsecure: false
      }
      secrets: concat([
        { name: 'entra-client-secret', value: backendClientSecret }
        { name: 'entra-directory-client-secret', value: directoryClientSecret }
      ], sfSecrets)
    }
    template: {
      containers: [
        {
          name: 'backend'
          image: backendImage
          resources: resources
          env: concat([
            { name: 'DEPLOYED_AT', value: deployedAt }
            { name: 'DIRECTORY', value: 'entra' }
            { name: 'AUTH_ISSUER', value: directoryUrl }
            { name: 'BACKEND_API_HOST', value: '${directoryName}.${environment.properties.defaultDomain}' }
            { name: 'OPENAPI_ENABLED', value: 'false' }
            { name: 'ENTRA_TENANT_ID', value: entraTenantId }
            { name: 'ENTRA_DOMAIN', value: entraDomain }
            { name: 'ENTRA_AUTHORITY', value: entraAuthority }
            { name: 'ENTRA_API_APP_ID', value: entraApiAppId }
            { name: 'ENTRA_CLIENT_ID', value: backendClientId }
            { name: 'ENTRA_CLIENT_SECRET', secretRef: 'entra-client-secret' }
            { name: 'ENTRA_DIRECTORY_CLIENT_ID', value: directoryClientId }
            { name: 'ENTRA_DIRECTORY_CLIENT_SECRET', secretRef: 'entra-directory-client-secret' }
            { name: 'SF_ENABLED', value: toLower(string(sfEnabled)) }
            { name: 'SF_MANAGES_UNDERWRITING_COMPANY', value: toLower(string(sfManagesUnderwritingCompany)) }
            { name: 'DRY_RUN', value: toLower(string(dryRun)) }
            // The app starts whenever someone opens it after a quiet spell: that must not start a sync.
            { name: 'SYNC_SCHEDULE_RUN_ON_STARTUP', value: 'false' }
          ], sfEnv)
        }
      ]
      scale: scale
    }
  }
}

resource sample 'Microsoft.App/containerApps@2024-03-01' = {
  name: sampleName
  location: location
  properties: {
    environmentId: environment.id
    workloadProfileName: 'Consumption'
    configuration: {
      activeRevisionsMode: 'Single'
      ingress: {
        external: true
        targetPort: 8086
        allowInsecure: false
      }
      secrets: [
        { name: 'entra-sample-client-secret', value: sampleClientSecret }
      ]
    }
    template: {
      containers: [
        {
          name: 'sample'
          image: sampleImage
          resources: resources
          env: [
            { name: 'DEPLOYED_AT', value: deployedAt }
            { name: 'SAMPLE_HOST', value: '0.0.0.0' }
            { name: 'SAMPLE_PORT', value: '8086' }
            { name: 'SAMPLE_PUBLIC_URL', value: sampleUrl }
            { name: 'SAMPLE_AUTH', value: 'entra' }
            // The token service's client secret: not used with Entra, but the app does not start without one.
            { name: 'SAMPLE_CLIENT_SECRET', value: 'not-used-with-entra' }
            { name: 'ENTRA_AUTHORITY', value: entraAuthority }
            { name: 'ENTRA_API_APP_ID', value: entraApiAppId }
            { name: 'ENTRA_SAMPLE_CLIENT_ID', value: sampleClientId }
            { name: 'ENTRA_SAMPLE_CLIENT_SECRET', secretRef: 'entra-sample-client-secret' }
          ]
        }
      ]
      scale: scale
    }
  }
}

output directoryUrl string = directoryUrl
output sampleUrl string = sampleUrl
