"""One authenticated loopback connection for a MagicDesk test command and its driver."""
import secrets
import socket
import threading


def run_channel(invoke, exchange, *, accept_timeout, io_timeout, finish_timeout):
    token = secrets.token_hex(32)
    errors = []
    lock = threading.Lock()
    active = None
    stopping = False
    with socket.socket() as listener:
        listener.bind(('127.0.0.1', 0))
        listener.listen(1)
        listener.settimeout(accept_timeout)

        def serve():
            nonlocal active
            try:
                connection, _ = listener.accept()
                with connection:
                    with lock:
                        if stopping:
                            return
                        active = connection
                    connection.settimeout(io_timeout)
                    with connection.makefile('rwb') as stream:
                        if not secrets.compare_digest(stream.read(len(token)), token.encode('ascii')):
                            raise IOError('Unrecognized fixture transfer peer')
                        exchange(stream)
            except BaseException as error:
                errors.append(error)

        worker = threading.Thread(target=serve, name='fixture-channel', daemon=True)
        worker.start()
        try:
            nc = f'/system/bin/toybox nc -w {io_timeout} 127.0.0.1 {listener.getsockname()[1]}'
            result = invoke('printf %s ' + token, nc)
            # EVENT_WAIT: authenticated peer reaches EOF after the command; never replay on timeout.
            worker.join(finish_timeout)
            if worker.is_alive():
                raise TimeoutError('Fixture channel did not finish')
            if errors:
                raise errors[0]
            return result
        finally:
            with lock:
                stopping = True
                for channel in (listener, active):
                    if channel is not None:
                        try:
                            channel.shutdown(socket.SHUT_RDWR)
                        except OSError:
                            pass
            # Socket shutdown wakes I/O. Caller-supplied callbacks cannot be interrupted.
            worker.join(accept_timeout)
            if worker.is_alive():
                raise TimeoutError('Fixture channel callback did not stop')
