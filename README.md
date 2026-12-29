Salesforce Data Store for Fess
[![Java CI with Maven](https://github.com/codelibs/fess-ds-salesforce/actions/workflows/maven.yml/badge.svg)](https://github.com/codelibs/fess-ds-salesforce/actions/workflows/maven.yml)
==========================

## Overview

Salesforce Data Store is an extension for Fess Data Store Crawling.

## Installation

Install it from the Fess admin UI, under System > Plugin, or place the jar
manually:

1. Download `fess-ds-salesforce-X.X.X.jar` from the
   [CodeLibs repository](https://maven.codelibs.org/release/org/codelibs/fess/fess-ds-salesforce/)
   (15.7.0 and earlier are on
   [Maven Central](https://repo1.maven.org/maven2/org/codelibs/fess/fess-ds-salesforce/)).
2. Copy it to `$FESS_HOME/app/WEB-INF/plugin` (`/usr/share/fess/app/WEB-INF/plugin`
   for a package install).
3. Restart Fess.

## Getting Started

### Parameters

```
base_url=https://login.salesforce.com
auth_type=oauth_token
username=admin@example.com
client_id=...
private_key=...
number_of_threads=1
ignore_error=true
custom=FessObj,...
FessObj.title=name
FessObj.contents=name,body
```

| Key | Value |
| --- | --- |
| *base_url* | URL of the Salesforce server (eg: `https://test.salesforce.com`) |
| *username* | Username |
| *auth_type* | `oauth_token` or `oauth_password` (if you choose `oauth_password`, you have to set `password`, `client_secret` and `security_token`) |
| *client_id* | Consumer key |
| *private_key* | Private key (required for `oauth_token` only) |
| *password* | Password (required for `oauth_password` only) |
| *client_secret* | Consumer secret (required for `oauth_password` only) |
| *security_token* | Security token (required for `oauth_password` only) |
| *connection_timeout* | Connection timeout in milliseconds of each request to Salesforce (default: `20000`, `0`: no timeout) |
| *read_timeout* | Read timeout in milliseconds of each request to Salesforce (default: `0`, no timeout). A timed out request skips that object or aborts the crawl; either way the crawl fails (see [Errors](#errors)). |
| *ignore_error* | When `true` (default), a failed batch or batch status request costs only that object. When `false`, it stops the crawl at once. |
| *custom* | Names of the Custom Objects that you created on the Salesforce (split by `,`). |
| *${object_name}.title* | Field name of the Custom Objects that corresponds to titles of documents |
| *${object_name}.contents* | Field names of the Custom Objects that correspond to contents of documents |

Field names are not case-sensitive. A field which is `null` or which a record does not have (for example a relationship field such as `Owner.Name`) is left empty.

### Errors

If the records of an object cannot be read (a failed batch, a failed or timed out batch status request, unreadable results), a failure URL `SalesforceDataStore:<object name>` is recorded, the crawl goes on with the other objects, and it ends as failed. A failed request while creating a job or downloading its results stops the crawl, which also ends as failed. Fess then does not delete the documents of the previous crawls as stale; documents with an expiry date still expire on that date.

### Scripts

```
title="[" + object.type + "] " + object.title
digest=object.description
content=object.content
created=object.created
timestamp=object.last_modified
url=object.url
```

| Key | Value |
| --- | --- |
| *object.type* |  The type of the Salesforce object (e.g. `Case`, `User`, `Solution` ...) |
| *object.title* | The name of the Salesforce object. |
| *object.description* | A short description of the Salesforce object. |
| *object.content* | The text contents of the Salesforce object |
| *object.id* | The id of the Salesforce object |
| *object.content_length* | The content length of the Salesforce object |
| *object.created* | The time when the Salesforce object was created. |
| *object.last_modified* | The last time the Salesforce object was modified. |
| *object.url* | The URL of the Salesforce object  |
| *object.thumbnail* | The thumbnail URL of the Salesforce object |
