package xuanmo.aubade.core.storage;

public final class StorageException extends RuntimeException {
  public StorageException(String action, Throwable cause) {
    super(action, cause);
  }
}
