//! Versioned app documents created directly in the shared base. Older clients only import
//! their own legacy sources. Compare the observed bytes inside the same SQLite transaction.
use super::*;
use serde_json::Value;

impl<L: Legacy> Db<L> {
    pub fn local_document(
        &self,
        name: &str,
        update: Option<(Option<&str>, &Value)>,
    ) -> Result<Value, Error> {
        self.run(&[], &|db| {
            let tx = db.transaction_with_behavior(if update.is_some() {
                TransactionBehavior::Immediate
            } else {
                TransactionBehavior::Deferred
            })?;
            let row: Option<(String, i64, Vec<u8>)> = tx
                .query_row(
                    "SELECT source,kind,value FROM entries WHERE name=?1",
                    [name],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                )
                .optional()?;
            let previous = match row {
                Some((source, 0, bytes)) if source == name => Some(bytes),
                Some(_) => return Err(Fault::Failed(Error::Invalid)),
                None => None,
            };
            let revision = previous
                .as_ref()
                .map(|v| format!("{:x}", Sha256::digest(v)));
            let answer = match update {
                None => match previous {
                    Some(bytes) => {
                        let value: Value =
                            serde_json::from_slice(&bytes).map_err(|_| Error::Invalid)?;
                        serde_json::json!({"status":"available","revision":revision,"value":value})
                    }
                    None => serde_json::json!({"status":"missing"}),
                },
                Some((expected, _)) if expected != revision.as_deref() => {
                    serde_json::json!({"status":"conflict"})
                }
                Some((_, value)) => {
                    let bytes = serde_json::to_vec(value).map_err(|_| Error::Invalid)?;
                    let revision = format!("{:x}", Sha256::digest(&bytes));
                    put(&tx, name, name, Some(&Cell::Bytes(bytes)))?;
                    serde_json::json!({"status":"available","revision":revision,"value":value})
                }
            };
            tx.commit()?;
            if update.is_some() && answer["status"] == "available" {
                back_up(db, &self.path, false);
            }
            Ok(answer)
        })
    }
}
