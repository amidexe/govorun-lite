//! Secret Service is used only for protected records. An unavailable or locked
//! collection never becomes a missing record and never falls back to plaintext.
use super::{
    private_files,
    secure_files::{revision, Error},
    windows_secrets::Protected,
};
use secret_service::{blocking::SecretService, EncryptionType};
use std::{collections::HashMap, sync::Mutex};
use uuid::Uuid;

const ATTEMPT: &str = "account-auth-attempt-v1";
const LIMIT: usize = 9 * 1_048_576;
static WRITER: Mutex<()> = Mutex::new(());

pub struct Store {
    service: String,
    installation: private_files::Store,
    attempt: Mutex<Option<String>>,
}

impl Store {
    pub fn new(service: &str, root: &std::path::Path) -> Self {
        Self {
            service: service.into(),
            installation: private_files::Store::new(root.join("installation")),
            attempt: Mutex::new(None),
        }
    }

    pub fn installation_id(&self) -> Result<String, Error> {
        let _guard = WRITER.lock().map_err(|_| Error::Unavailable)?;
        let current = self
            .installation
            .read(&self.service, "installation-id")
            .map_err(|_| Error::Unavailable)?;
        if let Some(current) = current {
            return Uuid::parse_str(&current)
                .map(|id| id.hyphenated().to_string())
                .map_err(|_| Error::Invalid);
        }
        let generated = Uuid::new_v4().hyphenated().to_string();
        self.installation
            .write(&self.service, "installation-id", &generated)
            .map_err(|_| Error::Unavailable)?;
        Ok(generated)
    }

    pub fn unlock(&self) -> Result<(), Error> {
        let service = Self::connection()?;
        service
            .get_default_collection()
            .and_then(|collection| collection.unlock())
            .map_err(|_| Error::Unavailable)
    }

    fn connection() -> Result<SecretService<'static>, Error> {
        SecretService::connect(EncryptionType::Dh).map_err(|_| Error::Unavailable)
    }

    fn attributes<'a>(&'a self, key: &'a str) -> HashMap<&'a str, &'a str> {
        HashMap::from([("application", self.service.as_str()), ("slot", key)])
    }

    fn read_key(&self, key: &str) -> Result<Option<String>, Error> {
        if key == ATTEMPT {
            return Ok(self.attempt.lock().map_err(|_| Error::Unavailable)?.clone());
        }
        let service = Self::connection()?;
        let result = service
            .search_items(self.attributes(key))
            .map_err(|_| Error::Unavailable)?;
        if !result.locked.is_empty() || result.unlocked.len() > 1 {
            return Err(Error::Unavailable);
        }
        let Some(item) = result.unlocked.first() else {
            return Ok(None);
        };
        let data = item.get_secret().map_err(|_| Error::Unavailable)?;
        if data.len() > LIMIT {
            return Err(Error::Invalid);
        }
        String::from_utf8(data)
            .map(Some)
            .map_err(|_| Error::Invalid)
    }

    fn write_key(&self, key: &str, value: &str) -> Result<(), Error> {
        if value.len() > LIMIT {
            return Err(Error::Invalid);
        }
        if key == ATTEMPT {
            *self.attempt.lock().map_err(|_| Error::Unavailable)? = Some(value.into());
            return Ok(());
        }
        let service = Self::connection()?;
        let collection = service
            .get_default_collection()
            .map_err(|_| Error::Unavailable)?;
        collection
            .ensure_unlocked()
            .map_err(|_| Error::Unavailable)?;
        collection
            .create_item(
                govorun_core::PRODUCT_NAME,
                self.attributes(key),
                value.as_bytes(),
                true,
                "application/json",
            )
            .map(|_| ())
            .map_err(|_| Error::Unavailable)
    }

    fn delete_key(&self, key: &str) -> Result<(), Error> {
        if key == ATTEMPT {
            *self.attempt.lock().map_err(|_| Error::Unavailable)? = None;
            return Ok(());
        }
        let service = Self::connection()?;
        let result = service
            .search_items(self.attributes(key))
            .map_err(|_| Error::Unavailable)?;
        if !result.locked.is_empty() {
            return Err(Error::Unavailable);
        }
        for item in result.unlocked {
            item.delete().map_err(|_| Error::Unavailable)?;
        }
        Ok(())
    }
}

impl Protected for Store {
    fn read(&self, key: &str) -> Result<Option<String>, Error> {
        let _guard = WRITER.lock().map_err(|_| Error::Unavailable)?;
        self.read_key(key)
    }
    fn write(&self, key: &str, value: &str) -> Result<(), Error> {
        let _guard = WRITER.lock().map_err(|_| Error::Unavailable)?;
        self.write_key(key, value)
    }
    fn delete(&self, key: &str) -> Result<(), Error> {
        let _guard = WRITER.lock().map_err(|_| Error::Unavailable)?;
        self.delete_key(key)
    }
    fn compare_write(
        &self,
        key: &str,
        expected: Option<&str>,
        value: &str,
    ) -> Result<String, Error> {
        let _guard = WRITER.lock().map_err(|_| Error::Unavailable)?;
        if self.read_key(key)?.as_deref().map(revision).as_deref() != expected {
            return Err(Error::Conflict);
        }
        self.write_key(key, value)?;
        Ok(revision(value))
    }
    fn restart(&self) -> Result<(), Error> {
        let _guard = WRITER.lock().map_err(|_| Error::Unavailable)?;
        self.delete_key("account-session-v2")?;
        self.delete_key("ready-pass-pool-v1")?;
        self.delete_key(ATTEMPT)
    }
}
